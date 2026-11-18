"""AGV 한 대의 메시지 처리(VDA 5050). MQTT 라이브러리를 모른다 → 받은 payload 를 넣고, 내보낼 메시지를 돌려받는다.

토픽: uagv/v2/ontrack/{agv_id}/{order|instantActions|state|connection} (interface.md §3.9).
"""
import json
from datetime import datetime, timezone

from agv.vehicle import AgvVehicle, Phase
from agv.order import OrderPlan, uint32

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
        self.action_results = {}  # 프로세스 수명 동안 actionId 멱등 결과 보존
        self.action_inputs = {}
        self.visible_actions = {}
        self._capturing_transitions = False
        self._transition_messages = []
        vehicle.action_changed = self._capture_transition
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
        if not uint32(data.get("orderUpdateId")):
            self.v._reject("orderUpdateError", "orderUpdateId는 UInt32여야 한다")
            return self._with_state_if_dirty()
        try:
            plan = OrderPlan.parse(data, self.v.master)
            if any(aid in self.action_results for aid in plan.action_definitions()):
                raise ValueError("노드 actionId와 instant actionId가 충돌한다")
            continuing = plan.order_id == self.v.order_id and self.v.phase in (Phase.MOVING, Phase.DWELL, Phase.WAITING)
            if self.v.accept_plan(plan) and not continuing:
                self.visible_actions.clear()
        except (ValueError, TypeError, KeyError) as exc:
            self.v._reject("orderError", str(exc))
        return self._with_state_if_dirty()

    def _action_error(self, error_type, description, aid=None):
        self.v._reject(error_type, description)
        if aid is not None:
            self.v.errors[-1]["errorReferences"] = [
                {"referenceKey": "actionId", "referenceValue": aid}]

    def _on_instant(self, data):
        if not isinstance(data, dict):
            self._action_error("validationError", "instantActions 객체가 필요하다")
            return self._with_state_if_dirty()
        if data.get("serialNumber") not in (None, self.agv_id):
            return []
        actions = data.get("actions")
        if not isinstance(actions, list):
            self._action_error("validationError", "actions 배열이 필요하다")
            return self._with_state_if_dirty()
        for a in actions:
            if not isinstance(a, dict):
                self._action_error("validationError", "action 객체가 필요하다")
                continue
            aid, kind = a.get("actionId"), a.get("actionType")
            if not isinstance(aid, str) or not aid.strip() or not isinstance(kind, str) or not kind:
                self._action_error("validationError", "문자열 actionId와 actionType이 필요하다")
                continue
            if aid in self.v.order_action_ids:
                self._action_error("validationError", "노드 액션과 instant actionId 충돌", aid)
                continue
            signature = json.dumps(a, sort_keys=True)
            if aid in self.action_results:
                if self.action_inputs[aid] != signature:
                    self._action_error("validationError", "같은 actionId의 내용이 다르다", aid)
                else:
                    self.visible_actions[aid] = self.action_results[aid]
                    if kind == "cancelOrder" and self.action_results[aid]["actionStatus"] == "RUNNING" and self.v.cancel_pending:
                        self.v.cancel()  # 단절 전 취소의 동일 actionId 재시도도 복귀 장벽을 해제한다.
                self.v.dirty = True
                continue
            entry = {"actionId": aid, "actionType": kind, "actionStatus": "FINISHED"}
            self.action_inputs[aid] = signature
            self.action_results[aid] = entry
            self.visible_actions[aid] = entry
            reason = None
            if a.get("actionParameters") not in (None, []) or a.get("blockingType") not in (None, "NONE", "SOFT", "HARD"):
                reason = "지원하지 않는 action 매개변수"
            elif kind == "startPause":
                self.v.paused = True
                self.v.speed = 0.0
            elif kind == "stopPause":
                self.v.paused = False
            elif kind == "cancelOrder":
                if not self.v.cancel():
                    reason = "취소할 진행 중 order가 없다"
                elif self.v.cancel_pending:
                    entry["actionStatus"] = "RUNNING"
            else:
                reason = "지원하지 않는 actionType"
            if reason:
                entry.update(actionStatus="FAILED", resultDescription=reason)
                error_type = "noOrderToCancel" if kind == "cancelOrder" and reason == "취소할 진행 중 order가 없다" else "validationError"
                self._action_error(error_type, reason, aid)
            self.v.dirty = True
        return self._with_state_if_dirty()

    def _with_state_if_dirty(self, error=None):
        if error:
            self.v._reject(*error)
        return [self.state_message()] if self.v.dirty else []

    # ---- 시간 ----
    def tick(self, dt, wall_dt=None):
        """이동은 dt, 주기 발행은 실제 경과 시간 기준. 순수 코어 시험은 둘을 같게 쓴다."""
        self._capturing_transitions = True
        try:
            self.v.advance(dt)
        finally:
            self._capturing_transitions = False
        if not self.v.cancel_pending:
            for result in self.action_results.values():
                if result["actionType"] == "cancelOrder" and result["actionStatus"] == "RUNNING":
                    result["actionStatus"] = "FINISHED"
                    self.v.dirty = True
        self.since_state += dt if wall_dt is None else wall_dt
        messages, self._transition_messages = self._transition_messages, []
        if self.v.dirty or self.since_state >= STATE_PERIOD_SEC - 1e-9:
            messages.append(self.state_message())
        return messages

    def _capture_transition(self):
        if self._capturing_transitions:
            self._transition_messages.append(self.state_message())

    def transport_disconnected(self):
        self.v.transport_disconnected()

    def transport_connected(self):
        self.v.transport_connected()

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
        first_seq = v.sequence_offset + 2 * (v.idx if v.path else 0)
        node_states = []
        base = v.idx if v.phase == Phase.DWELL or v.action_blocked else v.idx + 1
        for k, n in enumerate(pending):
            definition = v.plan.nodes[base+k] if v.plan else None
            node_states.append({"nodeId": n, "sequenceId": v.sequence_offset + 2 * (base + k),
                                "released": definition["released"] if definition else True})
        edge_states = []
        for k, (a, b) in enumerate(v.pending_edges()):
            definition = v.plan.edges[v.idx+k] if v.plan else None
            edge_states.append({"edgeId": definition["edgeId"] if definition else f"{a}->{b}",
                                "sequenceId": v.sequence_offset + 2 * (v.idx + k) + 1,
                                "released": definition["released"] if definition else True})
        vx = v.speed if v.driving else 0.0
        body = {
            "headerId": self.header["state"],
            "timestamp": utc_stamp(self.now_fn()),
            "version": VERSION,
            "manufacturer": MANUFACTURER,
            "serialNumber": self.agv_id,
            "orderId": v.order_id,
            "orderUpdateId": v.order_update_id,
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
            "loads": [{"loadId": lid, "loadType": v.load_type} for lid in v.loads],
            "batteryState": {"batteryCharge": round(v.battery, 2), "charging": v.charging},
            "actionStates": v.order_action_states() + [dict(a) for a in self.visible_actions.values()],
            "errors": [{"errorType": e["errorType"], "errorLevel": e["errorLevel"],
                        "errorDescription": e["errorDescription"],
                        **({"errorReferences": e["errorReferences"]} if "errorReferences" in e else {})} for e in v.errors],
            "safetyState": {"eStop": "NONE", "fieldViolation": False},
        }
        return (self.topic_state, json.dumps(body), 0, False)
