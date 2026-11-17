"""AGV 한 대의 움직임(MQTT 없음). 시간은 advance(dt)로만 흐른다 → 가짜 시계 없이 시험할 수 있다.

order 의 노드 목록대로 간선 길이만큼 걸려 이동하고, 적재 노드와 마지막 노드에서 멈춘다.
값(속도·배터리 소모·충전 속도)은 기준정보에서 온다.
"""
import math
from enum import Enum

from common.masterdata import MasterData

LOAD_MARK = "적재"  # station_type 에 이 글자가 있는 노드에서 싣는다(예: 차체 적재, 하역·적재)


class Phase(Enum):
    IDLE = "IDLE"      # order 없음
    MOVING = "MOVING"
    DWELL = "DWELL"    # 싣거나 내리느라 멈춤
    DONE = "DONE"      # order 끝. orderId 는 다음 order 가 올 때까지 남긴다


class AgvVehicle:
    def __init__(self, spec, master: MasterData, dwell_sec=5.0, battery=100.0, error_ttl_sec=10.0):
        self.spec = spec
        self.agv_id = spec.agv_id
        self.master = master
        self.dwell_sec = dwell_sec
        self.error_ttl_sec = error_ttl_sec
        home = master.stations[spec.home_station].node_id
        self.node = home
        self.x, self.y = master.nodes[home].x, master.nodes[home].y
        self.theta = 0.0
        self.battery = float(battery)
        self.charging = False
        self.paused = False
        self.speed = 0.0
        self.order_id = ""
        self.order_update_id = 0
        self.sequence_offset = 0
        self.order_versions = {}  # 수락한 주문별 최댓값. 프로세스 메모리 범위.
        self.cancel_pending = False
        self.path = []
        self.idx = 0               # path 에서 마지막으로 지난(또는 서 있는) 노드
        self.progress = 0.0        # 현재 간선에서 이미 간 거리(m)
        self.phase = Phase.IDLE
        self.dwell_kind = None     # "pick" | "drop"
        self.dwell_left = 0.0
        self.loads = []
        self.errors = []           # {"errorType", "errorLevel", "errorDescription", "age"}
        self.dirty = True          # 상태가 바뀌어 바로 내보내야 함
        self.load_id_of = lambda order_id: order_id  # task_id → 차량 번호(알면)
        m = master.setting
        self.move_drain = float(m("이동 소모율", 0.012))
        self.idle_drain = float(m("대기 소모율", 0.0003))
        self.charge_rate = float(m("충전 속도", 0.1))

    # ---- order ----
    def accept_order(self, order_id, path, order_update_id=0, start_sequence_id=0):
        """수락하면 True. 거절하면 errors 에 이유를 남기고 False(상태는 바뀌지 않는다)."""
        if not isinstance(order_id, str) or not order_id:
            return self._reject("orderError", "orderId 문자열이 필요하다")
        if (isinstance(order_update_id, bool) or not isinstance(order_update_id, int)
                or not 0 <= order_update_id < 2 ** 32):
            return self._reject("orderUpdateError", "orderUpdateId는 UInt32여야 한다")
        if (isinstance(start_sequence_id, bool) or not isinstance(start_sequence_id, int)
                or not 0 <= start_sequence_id < 2 ** 32 or start_sequence_id % 2):
            return self._reject("orderUpdateError", "노드 sequenceId는 UInt32 짝수여야 한다")
        previous = self.order_versions.get(order_id)
        if previous is not None:
            if order_update_id < previous:
                return self._reject("orderUpdateError", "과거 orderUpdateId는 수락하지 않는다")
            if order_update_id == previous:
                self.dirty = True  # 중복 재전송에는 현재 상태를 보고하고 재실행하지 않는다.
                return False
            if order_id != self.order_id:
                return self._reject("orderUpdateError", "다른 주문으로 전환된 과거 orderId는 새 ID로 재계획한다")
        if self.phase in (Phase.MOVING, Phase.DWELL) or self.cancel_pending:
            return self._reject("orderUpdateError", "진행/취소 중 order 교체는 지원하지 않는다. 취소 FINISHED 확인 필요")
        if self.loads and order_id != self.order_id:
            return self._reject("orderError", "적재 중 다른 작업을 시작할 수 없다")
        expected_sequence = self.sequence_offset + 2 * self.idx if order_id == self.order_id else 0
        if start_sequence_id != expected_sequence:
            return self._reject("orderUpdateError", f"시작 sequenceId는 {expected_sequence}여야 한다")
        if not path:
            return self._reject("orderError", "노드 목록이 비어 있다")
        for n in path:
            if n not in self.master.nodes:
                return self._reject("orderError", f"없는 노드 {n}")
        if path[0] != self.node:
            return self._reject("orderError", f"시작 노드 {path[0]} 가 현재 위치 {self.node} 와 다르다")
        for a, b in zip(path, path[1:]):
            if (a, b) not in self.master.edge_length:
                return self._reject("orderError", f"없는 간선 {a}->{b}")
        if self.battery <= 0:
            return self._reject("batteryError", "배터리가 없어 움직일 수 없다")
        self.errors = []
        self.order_id = order_id
        self.order_update_id = order_update_id
        self.order_versions[order_id] = order_update_id
        self.sequence_offset = start_sequence_id
        self.cancel_pending = False
        self.path = list(path)
        self.idx = 0
        self.progress = 0.0
        self.charging = False
        if len(path) == 1:
            self._start_dwell("drop")
        elif self._is_load_node(path[0]) and not self.loads:
            self._start_dwell("pick")
        else:
            self.phase = Phase.MOVING
        self.dirty = True
        return True

    def cancel(self):
        """이동 중에는 다음 노드에서 취소 완료. 적재물과 orderId는 보존한다."""
        if self.cancel_pending:
            return True
        if self.phase not in (Phase.MOVING, Phase.DWELL):
            return False
        if self.phase == Phase.MOVING and self.progress > 1e-9:
            self.cancel_pending = True
        else:
            self._finish_cancel()
        self.dirty = True
        return True

    def _finish_cancel(self):
        # path/idx는 마지막 sequence 보고용으로 보존. pending_*는 IDLE이면 빈 배열.
        self.cancel_pending = False
        self.progress = 0.0
        self.phase = Phase.IDLE
        self.dwell_kind = None
        self.dwell_left = 0.0
        self.speed = 0.0
        self.dirty = True

    def _reject(self, error_type, description):
        self.errors = [{"errorType": error_type, "errorLevel": "WARNING",
                        "errorDescription": description, "age": 0.0}]
        self.dirty = True
        return False

    # ---- 시간 ----
    def advance(self, dt):
        for e in self.errors:
            e["age"] += dt
        if self.errors and self.errors[0]["age"] >= self.error_ttl_sec:
            self.errors = []
            self.dirty = True
        remaining = dt
        while remaining > 1e-9:
            if self.paused or self.phase in (Phase.IDLE, Phase.DONE):
                self._idle(remaining)
                self.speed = 0.0
                return
            if self.phase == Phase.MOVING:
                remaining = self._move(remaining)
            else:
                remaining = self._dwell(remaining)

    def _idle(self, dt):
        station = self.master.station_of_node(self.node)
        at_charger = station is not None and "충전" in station.station_type
        charging = at_charger and not self.paused and self.phase in (Phase.IDLE, Phase.DONE)
        if charging and self.battery < 100.0:
            self.battery = min(100.0, self.battery + self.charge_rate * dt)
        else:
            self.battery = max(0.0, self.battery - self.idle_drain * dt)
        if charging != self.charging:
            self.charging = charging
            self.dirty = True

    def _move(self, dt):
        a, b = self.path[self.idx], self.path[self.idx + 1]
        length = self.master.edge_length[(a, b)]
        v = self.spec.speed_loaded_mps if self.loads else self.spec.speed_empty_mps
        if self.battery <= 0:  # 가던 중 배터리가 바닥나면 선다
            self.speed = 0.0
            return 0.0
        self.speed = v
        na, nb = self.master.nodes[a], self.master.nodes[b]
        self.theta = math.atan2(nb.y - na.y, nb.x - na.x)
        need = (length - self.progress) / v
        if dt < need:
            self.progress += v * dt
            self.battery = max(0.0, self.battery - self.move_drain * v * dt)
            self._place(na, nb, length)
            return 0.0
        self.battery = max(0.0, self.battery - self.move_drain * (length - self.progress))
        self.progress = 0.0
        self.idx += 1
        self.node = b
        self.x, self.y = nb.x, nb.y
        self.dirty = True
        if self.cancel_pending:
            self._finish_cancel()
        elif self.idx == len(self.path) - 1:
            self._start_dwell("drop")
        elif self._is_load_node(b) and not self.loads:
            self._start_dwell("pick")
        return dt - need

    def _place(self, na, nb, length):
        f = self.progress / length
        self.x = na.x + (nb.x - na.x) * f
        self.y = na.y + (nb.y - na.y) * f

    def _dwell(self, dt):
        use = min(dt, self.dwell_left)
        self.dwell_left -= use
        self.battery = max(0.0, self.battery - self.idle_drain * use)
        if self.dwell_left > 1e-9:
            return 0.0
        self.dirty = True
        if self.dwell_kind == "pick":
            self.loads = [self.load_id_of(self.order_id)]
            self.phase = Phase.MOVING
        else:
            self.loads = []
            self.phase = Phase.DONE  # order 끝. orderId 는 그대로 둔다
            self.speed = 0.0
        self.dwell_kind = None
        return dt - use

    def _start_dwell(self, kind):
        self.phase = Phase.DWELL
        self.dwell_kind = kind
        self.dwell_left = self.dwell_sec
        self.speed = 0.0
        self.dirty = True

    def _is_load_node(self, node_id):
        s = self.master.station_of_node(node_id)
        return s is not None and LOAD_MARK in s.station_type

    # ---- 보고용 ----
    @property
    def driving(self):
        return self.phase == Phase.MOVING and not self.paused and self.speed > 0

    def pending_nodes(self):
        """아직 끝나지 않은 노드. 서서 싣거나 내리는 중인 노드도 끝난 것이 아니다."""
        if self.phase in (Phase.IDLE, Phase.DONE) or not self.path:
            return []
        return self.path[self.idx:] if self.phase == Phase.DWELL else self.path[self.idx + 1:]

    def pending_edges(self):
        if self.phase in (Phase.IDLE, Phase.DONE) or not self.path:
            return []
        return list(zip(self.path[self.idx:], self.path[self.idx + 1:]))
