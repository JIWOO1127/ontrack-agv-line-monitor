"""T3-41 v2 사건 배열 연결 시험용 모델. Node-RED 영속 컨텍스트는 DAS 책임."""
import json
import uuid
from dataclasses import dataclass, field

from production.contract import to_message
from production.events import BodyRegistered, EquipEvent, Step


def event_message_id(run_id, seq):
    return str(uuid.uuid5(uuid.UUID(run_id), str(seq)))


@dataclass
class EventBuffer:
    capacity: int = 256
    run_id: str = field(default_factory=lambda: str(uuid.uuid4()))
    last_seq: int = 0
    rows: list = field(default_factory=list)

    def __post_init__(self):
        if isinstance(self.capacity, bool) or not isinstance(self.capacity, int) or self.capacity < 1:
            raise ValueError("사건 버퍼 크기는 양의 정수여야 한다")

    def prepare(self, events, start):
        """발행 전 독립 복사본을 만든다. 상태 사건은 Buffer에 넣지 않는다."""
        seq, rows = self.last_seq, list(self.rows)
        for event in events:
            if not isinstance(event, (BodyRegistered, EquipEvent, Step)):
                continue
            if seq >= 2 ** 32 - 1:
                raise OverflowError("사건 순번 상한. 새 RunId의 서버 실행이 필요하다")
            seq += 1
            topic, body = to_message(event, start, msg_id=event_message_id(self.run_id, seq))
            timestamp = body.pop("ts")
            body.pop("msg_id")
            rows.append(json.dumps({"seq": seq, "t": timestamp, "topic": topic.removeprefix("ontrack/v1/"),
                                    "body": body}, ensure_ascii=False, allow_nan=False))
        return EventBuffer(self.capacity, self.run_id, seq, rows[-self.capacity:])
