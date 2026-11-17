"""코어의 사건(events.py)을 계약 메시지(interface.md §3.1·3.3·3.4·3.5)로 바꾼다.

운영에서 이 메시지를 만드는 것은 설비 DAS(OPC UA 노드 변화 → 토픽)이다. 이 변환기는 시험과 --dry-run 에서
"DAS 가 만들 메시지"를 보여 주고, 코어가 계약 모양을 지키는지 확인하려고 둔다(시뮬레이터가 MQTT 를 직접 내지는 않는다).
"""
import uuid
from datetime import timedelta, timezone

from production.events import BodyRegistered, EquipEvent, EquipStatus, LineStatus, Step

KST = timezone(timedelta(hours=9))
PREFIX = "ontrack/v1/"


def _ts(start, t):
    """계약 §1: 보낼 때 +09:00, 밀리초."""
    return (start.astimezone(KST) + timedelta(seconds=t)).isoformat(timespec="milliseconds")


def to_message(event, start, msg_id=None, ts=None):
    """(토픽, 본문 dict). 본문에는 msg_id 와 ts 가 들어간다.

    ts 를 주면(실제 시각) 그것을 쓴다. 시간 배속을 쓰면 시뮬레이션 시각이 실제보다 앞서가 미래 시각이 되므로
    실행할 때는 실제 시각을 넘긴다.
    """
    head = {"msg_id": msg_id or str(uuid.uuid4()), "ts": ts or _ts(start, event.t)}
    if isinstance(event, BodyRegistered):
        return PREFIX + "vehicle/event", {**head, "event_type": "BODY_REGISTERED", "body_no": event.body_no,
                                          "spec": event.spec, "plan_id": event.plan_id, "plan_seq": event.plan_seq}
    if isinstance(event, Step):
        return PREFIX + "vehicle/event", {**head, "event_type": "STEP", "body_no": event.body_no,
                                          "step_id": event.step_id, "phase": event.phase, "result": event.result,
                                          "ng_code": event.ng_code}
    if isinstance(event, LineStatus):
        body = {**head, "zone_id": event.zone_id, "state": event.state}
        if event.occupied is not None:
            body.update(occupied=event.occupied, capacity=event.capacity)
        body["stop_reason"] = event.stop_reason
        return PREFIX + f"line/{event.zone_id}/status", body
    if isinstance(event, EquipStatus):
        return PREFIX + f"equip/{event.equip_id}/status", {
            **head, "equip_id": event.equip_id, "state": event.state, "current_body_no": event.current_body_no,
            "alarm_code": event.alarm_code, "source": "OPC_UA"}
    if isinstance(event, EquipEvent):
        body = {**head, "equip_id": event.equip_id, "event_type": event.event_type}
        if event.event_type == "JUDGMENT":
            body.update(body_no=event.body_no, result=event.result, ng_code=event.ng_code)
        elif event.event_type == "KIT_CONSUMED":  # 계약에 필드가 정해져 있지 않다 → 추가 필드(허용). 확정 필요
            body.update(body_no=event.body_no, kit_code=event.kit_code, stock=event.stock)
        elif event.event_type == "KIT_SUPPLIED":  # 보충. 확정 필요
            body.update(kit_code=event.kit_code, qty=event.qty, stock=event.stock)
        else:  # FAULT(alarm_code) | RECOVER — 계약에 필드가 정해져 있지 않다. 확정 필요
            body["alarm_code"] = event.alarm_code
        return PREFIX + f"equip/{event.equip_id}/event", body
    raise TypeError(f"모르는 사건 {event!r}")
