"""Opt-in local production recovery. JSON only; no database or FMS ownership changes."""
import hashlib
import json
import math
import os
import random
import tempfile
import uuid
from dataclasses import asdict, is_dataclass
from datetime import datetime, timezone
from pathlib import Path

from production import events as event_types
from production.factory import Body, PHYSICAL_ZONES
from production.opcua_events import EventBuffer

VERSION = 1
STATE_FIELDS = ('start', 'now', 'ng_rate', 'takt', 'bf_capacity', 'produced', 'since_register',
                'plans', 'queue', 'registered_units', 'counter', 'stock', 'enforce_stock',
                'faults', 'external_stops', '_equip_state', '_line_state', 'events', 'occupancy', 'entry_wait')
EVENTS = {n: getattr(event_types, n) for n in ('BodyRegistered', 'Step', 'LineStatus', 'EquipStatus', 'EquipEvent')}


class CheckpointError(RuntimeError):
    pass


def encode(value):
    if isinstance(value, Body):
        return {'$body': value.body_no}
    if isinstance(value, datetime):
        return {'$time': value.isoformat()}
    if type(value).__name__ in EVENTS and type(value) is EVENTS[type(value).__name__]:
        return {'$event': type(value).__name__, 'data': encode(asdict(value))}
    if is_dataclass(value):
        return encode(asdict(value))
    if isinstance(value, dict):
        return {'$dict': [[encode(k), encode(v)] for k, v in sorted(value.items(), key=lambda kv: repr(kv[0]))]}
    if isinstance(value, tuple):
        return {'$tuple': [encode(x) for x in value]}
    if isinstance(value, set):
        return {'$set': [encode(x) for x in sorted(value, key=repr)]}
    if isinstance(value, list):
        return [encode(x) for x in value]
    if isinstance(value, float) and not math.isfinite(value):
        if math.isnan(value):
            raise CheckpointError('NaN은 저장할 수 없다')
        return {'$inf': 1 if value > 0 else -1}
    if value is None or type(value) in (str, int, float, bool):
        return value
    raise CheckpointError(f'지원하지 않는 저장 타입: {type(value).__name__}')


def decode(value, bodies):
    if isinstance(value, list):
        return [decode(x, bodies) for x in value]
    if not isinstance(value, dict):
        return value
    if set(value) == {'$body'}:
        return bodies[value['$body']]
    if set(value) == {'$time'}:
        t = datetime.fromisoformat(value['$time'])
        if t.tzinfo is None:
            raise ValueError('시각에 timezone이 필요하다')
        return t
    if set(value) == {'$dict'}:
        return {decode(k, bodies): decode(v, bodies) for k, v in value['$dict']}
    for kind, make in (('$tuple', tuple), ('$set', set)):
        if set(value) == {kind}:
            return make(decode(x, bodies) for x in value[kind])
    if set(value) == {'$inf'} and value['$inf'] in (-1, 1):
        return math.inf * value['$inf']
    if set(value) == {'$event', 'data'} and value['$event'] in EVENTS:
        return EVENTS[value['$event']](**decode(value['data'], bodies))
    raise ValueError('알 수 없는 checkpoint JSON 타입')


def digest(value):
    return hashlib.sha256(json.dumps(value, ensure_ascii=False, sort_keys=True,
                                    separators=(',', ':'), allow_nan=False).encode('utf8')).hexdigest()


class Checkpoint:
    def __init__(self, path):
        self.path = Path(path).resolve()
        self.events = None
        self.revision_floor = 0
        self.saved_at = None
        self.physical_pending = set()
        self.restored = False
        self._lock = None

    def __enter__(self):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        lock = self.path.with_name(self.path.name + '.lock').open('a+b')
        try:
            if lock.tell() == 0:
                lock.write(b'0'); lock.flush()
            lock.seek(0)
            if os.name == 'nt':
                import msvcrt
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as exc:
            lock.close()
            raise CheckpointError('같은 checkpoint를 쓰는 생산 프로세스가 실행 중이다') from exc
        self._lock = lock
        return self

    def __exit__(self, *args):
        if self._lock:
            self._lock.close()
            self._lock = None

    def save(self, node, events, revision_floor=0):
        f = node.f
        if f._schedule:
            raise CheckpointError('checkpoint 모드에서는 callback 고장·공급 예약을 지원하지 않는다')
        try:
            payload = {'master': digest(encode(f.m)),
                       'options': [f.ng_rate, f.enforce_stock, f.takt],
                       'factory': {k: encode(getattr(f, k)) for k in STATE_FIELDS},
                       'bodies': {k: encode(vars(b)) for k, b in f.bodies.items()},
                       'rng': encode(f.rng.getstate()), 'seen_task_status': encode(node.seen_task_status),
                       'since_resend': node.since_resend, 'physical_seen': sorted(node.physical_status),
                       'event_buffer': asdict(events), 'revision_floor': revision_floor,
                       'saved_at': datetime.now(timezone.utc).isoformat()}
            document = {'version': VERSION, 'sha256': digest(payload), 'payload': payload}
            data = json.dumps(document, ensure_ascii=False, allow_nan=False).encode('utf8')
            self.path.parent.mkdir(parents=True, exist_ok=True)
            fd, name = tempfile.mkstemp(prefix=self.path.name + '.', suffix='.tmp', dir=self.path.parent)
            try:
                with os.fdopen(fd, 'wb') as out:
                    out.write(data); out.flush(); os.fsync(out.fileno())
                os.replace(name, self.path)
            finally:
                if os.path.exists(name):
                    os.unlink(name)
        except (OSError, ValueError, TypeError) as exc:
            raise CheckpointError(f'checkpoint 저장 실패: {exc}') from exc

    def restore(self, node):
        if not self.path.exists():
            return False
        try:
            if self.path.stat().st_size > 32 * 1024 * 1024:
                raise ValueError('저장 파일 크기 상한 초과')
            doc = json.loads(self.path.read_text(encoding='utf8'))
            if doc['version'] != VERSION or digest(doc['payload']) != doc['sha256']:
                raise ValueError('버전 또는 checksum 불일치')
            p, f = doc['payload'], node.f
            if p['master'] != digest(encode(f.m)):
                raise CheckpointError('기준정보가 checkpoint와 다르다. 자동 초기화하지 않는다')
            if p['options'] != [f.ng_rate, f.enforce_stock, f.takt]:
                raise CheckpointError('실행 옵션이 checkpoint와 다르다')
            if set(p['factory']) != set(STATE_FIELDS):
                raise ValueError('저장 필드 누락 또는 미지원 필드')
            bodies = {}
            for key, raw in p['bodies'].items():
                fields = decode(raw, {})
                if set(fields) != set(vars(Body('', '', '', 0))) or fields['body_no'] != key:
                    raise ValueError('차체 구조 불일치')
                b = Body(fields['body_no'], fields['spec'], fields['plan_id'], fields['plan_seq'])
                b.__dict__.update(fields); bodies[key] = b
            restored = {k: decode(v, bodies) for k, v in p['factory'].items()}
            self._validate(f.m, bodies, restored)
            rng = random.Random(); rng.setstate(decode(p['rng'], bodies))
            stream = EventBuffer(**p['event_buffer']); uuid.UUID(stream.run_id)
            seqs = [json.loads(row)['seq'] for row in stream.rows]
            if not 0 <= stream.last_seq < 2**32 or len(seqs) > stream.capacity:
                raise ValueError('사건 순번/용량 불일치')
            if seqs and (seqs != list(range(seqs[0], stream.last_seq + 1)) or seqs[0] < 1):
                raise ValueError('사건 버퍼 순번 불일치')
            if type(p['revision_floor']) is not int or not 0 <= p['revision_floor'] < 2**64-2:
                raise ValueError('관측 revision 불일치')
            seen = decode(p['seen_task_status'], bodies)
            if not isinstance(seen, set) or any(not isinstance(x, tuple) or len(x) != 2 for x in seen):
                raise ValueError('중복 방지 키 불일치')
            physical = set(p['physical_seen'])
            if not physical <= set(PHYSICAL_ZONES):
                raise ValueError('실물 원천 불일치')
            saved_at = datetime.fromisoformat(p['saved_at'])
            if saved_at.tzinfo is None:
                raise ValueError('저장 시각 timezone 누락')
            # Commit only after the entire document has been validated.
            f.__dict__.update(restored); f.bodies = bodies; f.rng = rng
            node.seen_task_status = seen
            node.since_resend = p['since_resend']
            node.wall_elapsed = 0.0
            node.physical_status = {source: ('STOP', 0.0) for source in physical}
            for source in physical:
                f.set_external_stop(source, True)
            self.physical_pending = physical
            self.saved_at = saved_at
            self.events, self.revision_floor = stream, p['revision_floor']
            self.restored = True
            return True
        except CheckpointError:
            raise
        except (OSError, ValueError, TypeError, KeyError, AttributeError, OverflowError) as exc:
            raise CheckpointError(f'checkpoint 복원 실패. 빈 공장으로 초기화하지 않음: {exc}') from exc

    @staticmethod
    def _validate(master, bodies, state):
        if not math.isfinite(state['now']) or state['now'] < 0 or state['start'].tzinfo is None:
            raise ValueError('공정 시각 불일치')
        if type(state['bf_capacity']) is not int or state['bf_capacity'] < 1:
            raise ValueError('BF 용량 불일치')
        occupied = set()
        for zone, values in state['occupancy'].items():
            if zone not in master.zones or len(values) > (state['bf_capacity'] if zone == 'BF' else 1):
                raise ValueError('구역/점유 용량 불일치')
            for b in values:
                if b.body_no in occupied or b.zone != zone or b.state in {'TRANSIT', 'WAIT_ENTRY'}:
                    raise ValueError('차체 점유 불일치')
                occupied.add(b.body_no)
        waiting = {b.body_no for b, zone in state['entry_wait'] if zone in master.zones}
        for b in bodies.values():
            if b.spec not in master.specs or not math.isfinite(b.left):
                raise ValueError('차체 사양/잔여시간 불일치')
            if b.state not in {'READY', 'PROCESSING', 'TRANSIT', 'WAIT_KIT', 'WAIT_EQUIPMENT', 'WAIT_ENTRY'}:
                raise ValueError('차체 상태 불일치')
            if b.state == 'WAIT_ENTRY' and b.body_no not in waiting:
                raise ValueError('입구 대기 누락')
            if b.state not in {'TRANSIT', 'WAIT_ENTRY'} and b.body_no not in occupied:
                raise ValueError('차체 위치 누락')

    def ensure_local_resume_safe(self, node):
        if self.restored and (node.seen_task_status or any(
                b.zone == 'BF' or b.state in {'TRANSIT', 'WAIT_ENTRY'} or
                (b.zone and b.zone.startswith('S') and b.state == 'READY') for b in node.f.bodies.values())):
            raise CheckpointError('생산 상태 복원 완료, 자동 재개 보류: BF/운송 경계는 FMS 현재 작업 대조가 필요하다')

    def accept_input(self, node, topic, payload):
        source = next((s for s in self.physical_pending if topic == f'ontrack/v1/equip/{s}/status'), None)
        if source:
            try:
                data = json.loads(payload)
                t = datetime.fromisoformat(data['ts'])
                age = (datetime.now(timezone.utc) - t).total_seconds()
                if t < self.saved_at or not 0 <= age < 5:
                    raise ValueError('재시작 이전 또는 오래된 실물 신호')
            except (ValueError, TypeError, KeyError):
                node.ignored.append((topic, '복구 후 최신 실물 신호 대기'))
                return
            previous = len(node.ignored)
            node.on_message(topic, payload)
            if len(node.ignored) == previous:
                self.physical_pending.remove(source)
        else:
            node.on_message(topic, payload)
