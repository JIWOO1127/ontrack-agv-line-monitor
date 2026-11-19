"""AGV 한 대의 움직임(MQTT 없음). 시간은 advance(dt)로만 흐른다 → 가짜 시계 없이 시험할 수 있다.

order 의 노드 목록대로 간선 길이만큼 걸려 이동하고, 적재 노드와 마지막 노드에서 멈춘다.
값(속도·배터리 소모·충전 속도)은 기준정보에서 온다.
"""
import math
from enum import Enum

from common.masterdata import MasterData
from agv.order import OrderPlan, uint32

LOAD_MARK = "적재"  # legacy 경로에서 적재 후보 station_type(차체 적재, 하역·적재, 키트 적재)


class Phase(Enum):
    IDLE = "IDLE"      # order 없음
    MOVING = "MOVING"
    DWELL = "DWELL"    # 싣거나 내리느라 멈춤
    DONE = "DONE"      # order 끝. orderId 는 다음 order 가 올 때까지 남긴다
    WAITING = "WAITING"  # base 끝 또는 취급 실패. horizon을 완료로 처리하지 않는다.


class AgvVehicle:
    def __init__(self, spec, master: MasterData, dwell_sec=5.0, battery=100.0, error_ttl_sec=10.0,
                 handling_mode="auto"):
        self.spec = spec
        self.agv_id = spec.agv_id
        self.master = master
        self.dwell_sec = dwell_sec
        if not math.isfinite(dwell_sec) or dwell_sec < 0:
            raise ValueError("dwell_sec은 0 이상의 유한한 초여야 한다")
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
        self.load_type = 'BODY'
        self.errors = []           # {"errorType", "errorLevel", "errorDescription", "age"}
        self.dirty = True          # 상태가 바뀌어 바로 내보내야 함
        self.load_id_of = lambda order_id: order_id  # task_id → 차량 번호(알면)
        if handling_mode not in {"auto", "explicit"}:
            raise ValueError("handling_mode는 auto 또는 explicit")
        self.handling_mode = handling_mode
        self.plan = None
        self.explicit_handling = False
        self.order_fingerprints = {}
        self.order_action_history = {}  # (orderId, actionId): 결과/입력. 프로세스 메모리 범위.
        self.order_action_ids = []
        self.active_action = None
        self.action_blocked = False
        self.action_changed = lambda: None
        self.network_connected = True  # 순수 코어 기본값. 실제 runner는 첫 접속 전 false.
        self.recovery_required = False
        self.recovery_cancel_authorized = False
        m = master.setting
        self.move_drain = float(m("이동 소모율", 0.012))
        self.idle_drain = float(m("대기 소모율", 0.0003))
        self.charge_rate = float(m("충전 속도", 0.1))

    # ---- order ----
    def accept_order(self, order_id, path, order_update_id=0, start_sequence_id=0):
        """기존 경로 기반 호출 호환. 네트워크 입력은 accept_plan을 사용한다."""
        if not uint32(order_update_id):
            return self._reject("orderUpdateError", "orderUpdateId는 UInt32여야 한다")
        if not uint32(start_sequence_id, even=True):
            return self._reject("orderUpdateError", "노드 sequenceId는 UInt32 짝수여야 한다")
        try:
            plan = OrderPlan.legacy(order_id, path, order_update_id, start_sequence_id, self.master)
        except (ValueError, TypeError) as exc:
            return self._reject("orderError", str(exc))
        return self.accept_plan(plan)

    def accept_plan(self, incoming):
        """검증이 모두 끝난 뒤 한 번만 반영. active update는 기존 base prefix를 보존한다."""
        order_id, update = incoming.order_id, incoming.update
        previous = self.order_versions.get(order_id)
        if previous is not None:
            if update < previous:
                return self._reject("orderUpdateError", "과거 orderUpdateId는 수락하지 않는다")
            if update == previous:
                if self.order_fingerprints.get((order_id, update)) != incoming.fingerprint:
                    return self._reject("orderUpdateError", "같은 orderUpdateId의 내용이 다르다")
                self.dirty = True
                return False
            if order_id != self.order_id:
                return self._reject("orderUpdateError", "다른 주문으로 전환된 과거 orderId는 새 ID로 재계획한다")
        if not self.network_connected or self.recovery_required or self.cancel_pending:
            return self._reject("orderUpdateError", "통신 복구/취소 확인 전 주문을 변경할 수 없다")
        active = self.phase in (Phase.MOVING, Phase.DWELL, Phase.WAITING)
        plan = incoming
        if active:
            if order_id != self.order_id or self.plan is None:
                return self._reject("orderUpdateError", "진행 중 다른 주문을 수락할 수 없다")
            try:
                plan = self.plan.stitched(incoming)
                plan = OrderPlan.parse({"orderId": order_id, "orderUpdateId": update,
                                        "nodes": plan.nodes, "edges": plan.edges}, self.master)
            except ValueError as exc:
                return self._reject("orderUpdateError", str(exc))
            if plan.explicit and not self.explicit_handling:
                return self._reject("orderUpdateError", "진행 중 legacy 취급을 명시적 액션으로 바꿀 수 없다. 취소 후 새 주문 필요")
        if self.loads and order_id != self.order_id:
            return self._reject("orderError", "적재 중 다른 작업을 시작할 수 없다")
        if not active:
            expected_sequence = self.sequence_offset+2*self.idx if order_id == self.order_id else 0
            if incoming.nodes[0]["sequenceId"] != expected_sequence:
                return self._reject("orderUpdateError", f"시작 sequenceId는 {expected_sequence}여야 한다")
            if plan.path[0] != self.node:
                return self._reject("orderError", "첫 노드가 현재 위치와 다르다")
        definitions = plan.action_definitions()
        locations = plan.action_locations()
        for aid, (_, fingerprint) in definitions.items():
            old = self.order_action_history.get((order_id, aid))
            if old and (old["signature"] != fingerprint or
                        (old["state"]["actionStatus"] != "WAITING" and old["location"] != locations[aid])):
                return self._reject("orderUpdateError", "기존 actionId 내용 또는 이미 실행한 액션 위치를 변경할 수 없다")
        if self.battery <= 0:
            return self._reject("batteryError", "배터리가 없어 움직일 수 없다")
        old_order = self.order_id
        self.errors = []
        self.order_id = order_id
        self.order_update_id = update
        self.order_versions[order_id] = update
        self.order_fingerprints[(order_id, update)] = incoming.fingerprint
        self.plan = plan
        self.explicit_handling = (self.handling_mode == "explicit" or plan.explicit
                                 or (old_order == order_id and self.explicit_handling))
        history = [aid for aid in self.order_action_ids if old_order == order_id
                   and self.order_action_history[(order_id, aid)]["state"]["actionStatus"] in {"FINISHED", "FAILED"}]
        self.order_action_ids = list(dict.fromkeys(history+list(definitions)))
        for aid, (definition, fingerprint) in definitions.items():
            entry = self.order_action_history.setdefault((order_id, aid), {"signature": fingerprint, "definition": definition,
                "location": locations[aid],
                "state": {"actionId": aid, "actionType": definition["actionType"], "actionStatus": "WAITING"}})
            if entry["state"]["actionStatus"] == "WAITING":
                entry["location"] = locations[aid]
        self.cancel_pending = False
        self.path = plan.path
        self.charging = False
        if not active:
            self.sequence_offset = plan.nodes[0]["sequenceId"]
            self.idx = 0
            self.progress = 0.0
            self.active_action = None
            self.action_blocked = False
            self._arrived()
        elif self.phase == Phase.WAITING and not self.action_blocked:
            self._arrived()
        self.dirty = True
        return True

    def transport_disconnected(self):
        self.network_connected = False
        self.recovery_required |= self.phase in (Phase.MOVING, Phase.DWELL, Phase.WAITING) or bool(self.loads)
        self.recovery_cancel_authorized = False
        self.speed = 0.0
        self.dirty = True

    def transport_connected(self):
        self.network_connected = True
        self.dirty = True

    def order_action_states(self):
        return [dict(self.order_action_history[(self.order_id, aid)]["state"]) for aid in self.order_action_ids]

    def cancel(self):
        """이동 중에는 다음 노드에서 취소 완료. 적재물과 orderId는 보존한다."""
        if not self.network_connected:
            return False
        if self.cancel_pending:
            self.recovery_cancel_authorized = True
            return True
        if self.phase not in (Phase.MOVING, Phase.DWELL, Phase.WAITING):
            return False
        self.recovery_cancel_authorized = True
        for aid in self.order_action_ids:
            entry = self.order_action_history[(self.order_id, aid)]["state"]
            if entry["actionStatus"] in {"WAITING", "RUNNING", "PAUSED", "INITIALIZING"}:
                entry.update(actionStatus="FAILED", resultDescription="cancelOrder로 취소됨")
        self.active_action = None
        if self.phase == Phase.MOVING and self.progress > 1e-9:
            self.cancel_pending = True
        else:
            self._finish_cancel()
        self.dirty = True
        return True

    def _finish_cancel(self):
        # path/idx는 마지막 sequence 보고용으로 보존. pending_*는 IDLE이면 빈 배열.
        self.cancel_pending = False
        self.recovery_required = False
        self.recovery_cancel_authorized = False
        self.progress = 0.0
        self.phase = Phase.IDLE
        self.dwell_kind = None
        self.dwell_left = 0.0
        self.speed = 0.0
        self.action_blocked = False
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
            if (not self.network_connected or (self.recovery_required and not self.recovery_cancel_authorized)
                    or self.paused or self.phase in (Phase.IDLE, Phase.DONE, Phase.WAITING)):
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
        if self.plan and (self.idx >= len(self.plan.edges) or not self.plan.edges[self.idx]["released"]):
            self.phase = Phase.WAITING
            self.speed = 0.0
            self.dirty = True
            return 0.0
        a, b = self.path[self.idx], self.path[self.idx + 1]
        length = self.master.edge_length[(a, b)]
        v = self.spec.speed_loaded_mps if self.loads else self.spec.speed_empty_mps
        if self.battery <= 0:  # 가던 중 배터리가 바닥나면 선다
            self.speed = 0.0
            return 0.0
        was_stopped = self.speed == 0.0
        self.speed = v
        na, nb = self.master.nodes[a], self.master.nodes[b]
        self.theta = math.atan2(nb.y - na.y, nb.x - na.x)
        if was_stopped and not self.explicit_handling:
            # legacy 위치 추정에서도 다음 노드 도착 전에 출발 State를 보존한다.
            self.dirty = True
            self.action_changed()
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
        else:
            self._arrived()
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
        if self.explicit_handling:
            entry = self.order_action_history[(self.order_id, self.active_action)]
            load_id = {p["key"]: p["value"] for p in entry["definition"]["actionParameters"]}["loadId"]
            if self.dwell_kind == "pick":
                self.loads = [load_id]
                self.load_type = {p['key']: p['value'] for p in entry['definition']['actionParameters']}['loadType']
            else:
                self.loads = []
            entry["state"]["actionStatus"] = "FINISHED"
            self.active_action = None
            self.dwell_kind = None
            self._arrived()
            self.action_changed()
            return dt-use
        if self.dwell_kind == "pick":
            self.loads = [self.load_id_of(self.order_id)]
            self.load_type = 'KIT' if self.spec.agv_kind == '부품' else 'BODY'
            self.phase = Phase.MOVING
        else:
            self.loads = []
            self.phase = Phase.DONE  # order 끝. orderId 는 그대로 둔다
            self.speed = 0.0
        self.dwell_kind = None
        self.action_changed()  # legacy 적재/하역 완료도 큰 tick에서 중간 State를 보존한다.
        return dt - use

    def _arrived(self):
        if self.explicit_handling:
            for definition in self.plan.nodes[self.idx]["actions"]:
                aid = definition["actionId"]
                entry = self.order_action_history[(self.order_id, aid)]["state"]
                if entry["actionStatus"] == "FAILED":
                    self.action_blocked = True
                    self.phase = Phase.WAITING
                    self.speed = 0.0
                    return
                if entry["actionStatus"] != "WAITING":
                    continue
                params = {p["key"]: p["value"] for p in definition["actionParameters"]}
                kind, load = definition["actionType"], params["loadId"]
                reason = ("이미 화물을 적재하고 있음" if kind == "pick" and self.loads else
                          "하역 대상 loadId/type이 현재 적재물과 다름" if kind == "drop" and
                          (self.loads != [load] or params.get('loadType', self.load_type) != self.load_type) else None)
                if reason:
                    entry.update(actionStatus="FAILED", resultDescription=reason)
                    self._reject("actionError", reason)
                    self.errors[-1]["errorReferences"] = [{"referenceKey": "actionId", "referenceValue": aid}]
                    self.action_blocked = True
                    self.phase = Phase.WAITING
                    self.speed = 0.0
                    self.action_changed()
                    return
                entry["actionStatus"] = "RUNNING"
                self.active_action = aid
                self._start_dwell(kind)
                self.action_changed()
                return
            self.phase = (Phase.DONE if self.idx == len(self.path)-1 else
                          Phase.MOVING if self.plan.edges[self.idx]["released"] else Phase.WAITING)
            self.speed = 0.0
            self.dirty = True
        elif self.idx == len(self.path)-1:
            self._start_dwell("drop")
        elif self._is_load_node(self.node) and not self.loads:
            self._start_dwell("pick")
        else:
            self.phase = Phase.MOVING

    def _start_dwell(self, kind):
        self.phase = Phase.DWELL
        self.dwell_kind = kind
        self.dwell_left = self.dwell_sec
        self.speed = 0.0
        self.dirty = True
        if not self.explicit_handling:
            self.action_changed()  # 도착·정지 상태를 같은 tick의 취급 완료보다 먼저 보존한다.

    def _is_load_node(self, node_id):
        # Legacy FMS path = current position -> pickup -> final drop.
        # A previous drop cell is also '하역·적재'; it must not steal the new pickup.
        destination = self.master.station_of_node(self.path[-1]) if self.path else None
        if destination is None or "하역" not in destination.station_type:
            return False  # Empty reposition/charging orders do not imply a pickup.
        for index in range(len(self.path)-2, -1, -1):
            station = self.master.station_of_node(self.path[index])
            if (station is not None and station.agv_kind == self.spec.agv_kind
                    and LOAD_MARK in station.station_type):
                return self.idx == index and node_id == station.node_id
        return False

    # ---- 보고용 ----
    @property
    def driving(self):
        return (self.phase == Phase.MOVING and not self.paused and self.network_connected
                and (not self.recovery_required or self.recovery_cancel_authorized) and self.speed > 0)

    def pending_nodes(self):
        """아직 끝나지 않은 노드. 서서 싣거나 내리는 중인 노드도 끝난 것이 아니다."""
        if self.phase in (Phase.IDLE, Phase.DONE) or not self.path:
            return []
        return self.path[self.idx:] if self.phase == Phase.DWELL or self.action_blocked else self.path[self.idx + 1:]

    def pending_edges(self):
        if self.phase in (Phase.IDLE, Phase.DONE) or not self.path:
            return []
        return list(zip(self.path[self.idx:], self.path[self.idx + 1:]))
