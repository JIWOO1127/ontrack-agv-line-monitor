"""생산 시뮬레이터 코어가 내는 사건(도메인). MQTT·OPC UA 를 모른다.

설비 DAS 가 OPC UA 노드 변화를 읽어 만들 메시지(interface.md §3.1~3.5)와 1:1 로 대응한다.
`t` 는 시뮬레이션 시각(초). 시계는 Factory 가 쥔다.
"""
from dataclasses import dataclass


@dataclass(frozen=True)
class BodyRegistered:       # vehicle/event BODY_REGISTERED
    t: float
    body_no: str
    spec: str
    plan_id: str
    plan_seq: int


@dataclass(frozen=True)
class Step:                 # vehicle/event STEP
    t: float
    body_no: str
    step_id: str            # zone_id
    phase: str              # ARRIVE | START | END
    result: str | None = None   # END 에서만, 판정이 있는 공정(셀, Q1~Q3)만 OK | NG
    ng_code: str | None = None


@dataclass(frozen=True)
class LineStatus:           # line/{zone_id}/status
    t: float
    zone_id: str
    state: str              # RUN | BLOCKED
    occupied: int | None = None
    capacity: int | None = None
    stop_reason: str | None = None


@dataclass(frozen=True)
class EquipStatus:          # equip/{equip_id}/status
    t: float
    equip_id: str
    state: str              # RUN | IDLE | FAULT
    current_body_no: str | None = None
    alarm_code: str | None = None   # 고장이면 채운다


@dataclass(frozen=True)
class EquipEvent:           # equip/{equip_id}/event
    t: float
    equip_id: str
    event_type: str         # JUDGMENT | KIT_CONSUMED | KIT_SUPPLIED | FAULT | RECOVER
    body_no: str | None = None
    result: str | None = None
    ng_code: str | None = None
    kit_code: str | None = None
    stock: int | None = None        # KIT_CONSUMED·KIT_SUPPLIED: 그 셀·그 키트의 남은 수량(정수)
    qty: int | None = None          # KIT_SUPPLIED: 이번에 보충한 수량
    alarm_code: str | None = None   # FAULT
