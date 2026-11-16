"""AGV 한 대의 메시지 처리(VDA 5050). MQTT 라이브러리를 모른다 → 받은 payload 를 넣고, 내보낼 메시지를 돌려받는다.

토픽: uagv/v2/ontrack/{agv_id}/{order|instantActions|state|connection} (interface.md §3.9).
"""
import json
from datetime import datetime, timezone

from agv.vehicle import AgvVehicle, Phase

MANUFACTURER = "ontrack"
VERSION = "2.1.0"
MAP_ID = "plant-east"
STATE_PERIOD_SEC = 1.0
FMS_TASK_TOPIC = "ontrack/v1/fms/task"


def _topic(agv_id, leaf):
    return f"uagv/v2/{MANUFACTURER}/{agv_id}/{leaf}"


def utc_stamp(now: datetime) -> str:
    """계약 §3.9: YYYY-MM-DDTHH:mm:ss.ffZ"""
    now = now.astimezone(timezone.utc)
    return now.strftime("%Y-%m-%dT%H:%M:%S.") + f"{now.microsecond // 10000:02d}Z"


class AgvNode:
    def __init__(self, vehicle: AgvVehicle, now_fn=lambda: datetime.now(timezone.utc)):
        self.v = vehicle
        self.agv_id = vehicle.agv_id
        self.now_fn = now_fn
        self.header = {"state": 0, "connection": 0}
        self.since_state = 0.0
        self.body_of_task = {}
        vehicle.load_id_of = lambda order_id: self.body_of_task.get(order_id, order_id)
        self.topic_order = _topic(self.agv_id, "order")
        self.topic_instant = _topic(self.agv_id, "instantActions")
        self.topic_state = _topic(self.agv_id, "state")
        self.topic_connection = _topic(self.agv_id, "connection")

    @property
    def subscriptions(self):
        return [self.topic_order, self.topic_instant, FMS_TASK_TOPIC]

    # ---- 받기 ----
    def on_message(self, topic, payload):
        """받은 메시지 처리. 바로 내보낼 메시지 목록을 돌려준다."""
        try:
            data = json.loads(payload)
        except (ValueError, TypeError):
            return self._with_state_if_dirty(error=("orderError", "JSON 이 아니다"))
        if topic == self.topic_order:
            return self._on_order(data)
        if topic == self.topic_instant:
            return self._on_instant(data)
        if topic == FMS_TASK_TOPIC:
            if isinstance(data, dict) and data.get("task_id") and data.get("body_no"):
                self.body_of_task[data["task_id"]] = data["body_no"]
        return []

    def _on_order(self, data):
        if not isinstance(data, dict) or data.get("serialNumber") not in (None, self.agv_id):
            return []  # 다른 AGV 의 order
        nodes = sorted(data.get("nodes") or [], key=lambda n: n.get("sequenceId", 0))
        path = [n.get("nodeId") for n in nodes]
        self.v.accept_order(data.get("orderId") or "", path)
        return self._with_state_if_dirty()

    def _on_instant(self, data):
        actions = data.get("actions") if isinstance(data, dict) else None
        for a in actions or []:
            t = a.get("actionType")
            if t == "stopPause":
                self.v.paused = True
            elif t == "startPause":
                self.v.paused = False
            elif t == "cancelOrder":
                self.v.cancel()
            self.v.dirty = True
        return self._with_state_if_dirty()

    def _with_state_if_dirty(self, error=None):
        if error:
            self.v._reject(*error)
        return [self.state_message()] if self.v.dirty else []

    # ---- 시간 ----
    def tick(self, dt):
        """dt 초가 흘렀다. 1초가 지났거나 바뀐 것이 있으면 state 를 내보낸다."""
        self.v.advance(dt)
        self.since_state += dt
        if self.v.dirty or self.since_state >= STATE_PERIOD_SEC - 1e-9:
            return [self.state_message()]
        return []

    # ---- 만들기 ----
    def connection_message(self, state="ONLINE"):
        self.header["connection"] += 1
        body = {"headerId": self.header["connection"], "timestamp": utc_stamp(self.now_fn()),
                "version": VERSION, "manufacturer": MANUFACTURER, "serialNumber": self.agv_id,
                "connectionState": state}
        return (self.topic_connection, json.dumps(body), 1, True)

    def last_will(self):
        """브로커가 끊김을 알아챌 때 대신 내보낼 메시지(connection, retained).

        본문은 접속할 때 정해지므로 timestamp 는 접속 시각이다(VDA 5050: 실제 시각). 재접속하기 전에 다시 만든다.
        headerId 는 접속 직후 내보내는 ONLINE 다음 번호.
        """
        body = {"headerId": self.header["connection"] + 2, "timestamp": utc_stamp(self.now_fn()),
                "version": VERSION, "manufacturer": MANUFACTURER, "serialNumber": self.agv_id,
                "connectionState": "CONNECTIONBROKEN"}
        return (self.topic_connection, json.dumps(body), 1, True)

    def state_message(self):
        v = self.v
        self.header["state"] += 1
        self.since_state = 0.0
        v.dirty = False
        pending = v.pending_nodes()
        first_seq = 2 * (v.idx if v.path else 0)
        node_states = []
        base = v.idx if v.phase == Phase.DWELL else v.idx + 1
        for k, n in enumerate(pending):
            node_states.append({"nodeId": n, "sequenceId": 2 * (base + k), "released": True})
        edge_states = []
        for k, (a, b) in enumerate(v.pending_edges()):
            edge_states.append({"edgeId": f"{a}->{b}", "sequenceId": 2 * (v.idx + k) + 1, "released": True})
        vx = v.speed if v.driving else 0.0
        body = {
            "headerId": self.header["state"],
            "timestamp": utc_stamp(self.now_fn()),
            "version": VERSION,
            "manufacturer": MANUFACTURER,
            "serialNumber": self.agv_id,
            "orderId": v.order_id,
            "orderUpdateId": 0,
            "lastNodeId": v.node,
            "lastNodeSequenceId": first_seq,
            "nodeStates": node_states,
            "edgeStates": edge_states,
            "driving": v.driving,
            "paused": v.paused,
            "operatingMode": "AUTOMATIC",
            "agvPosition": {"x": round(v.x, 3), "y": round(v.y, 3), "theta": round(v.theta, 4),
                            "mapId": MAP_ID, "positionInitialized": True},
            "velocity": {"vx": round(vx, 3), "vy": 0.0, "omega": 0.0},
            "loads": [{"loadId": lid, "loadType": "BODY"} for lid in v.loads],
            "batteryState": {"batteryCharge": round(v.battery, 2), "charging": v.charging},
            "actionStates": [],
            "errors": [{"errorType": e["errorType"], "errorLevel": e["errorLevel"],
                        "errorDescription": e["errorDescription"]} for e in v.errors],
            "safetyState": {"eStop": "NONE", "fieldViolation": False},
        }
        return (self.topic_state, json.dumps(body), 0, False)
