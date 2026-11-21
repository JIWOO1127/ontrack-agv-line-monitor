"""T3-28 상태 노드 연결 시험용 서버. 생산 OPC UA 전체 출력은 아직 아니다.

한 서버에 설비별 읽기 전용 노드. 실제 PLC/인버터/충전기는 제외한다.
경로는 T3-41 제안을 시험하는 상대 경로이며 합의된 최종 태그가 아니다.
"""
import asyncio
import copy
import json
import math
from datetime import datetime, timezone, timedelta
from urllib.parse import urlparse

from asyncua import Server, ua
from production.opcua_events import EventBuffer

NAMESPACE_URI = "urn:ontrack:production-sim"
DEFAULT_ENDPOINT = "opc.tcp://127.0.0.1:4840/ontrack/"


def _token(value):
    if not isinstance(value, str) or not value or any(c in value for c in "/.\\"):
        raise ValueError(f"노드 식별자 오류: {value!r}")
    return value


def _integer(value, low, high):
    if isinstance(value, bool) or not isinstance(value, int) or not low <= value <= high:
        raise ValueError(f"정수 범위 오류: {value!r}")
    return value


def _text(value):
    if value is None:
        return ""
    if not isinstance(value, str):
        raise ValueError("문자열 또는 None이 필요하다")
    return value


def project(snapshot):
    """내부 snapshot을 타입이 명시된 설비별 노드로 변환. I/O 없음."""
    groups = {}
    for row in snapshot["equipments"]:
        equip = _token(row["equip_id"])
        # 기준정보의 대표 가상 설비만 시험한다. S1-PLC1/Q-CV1/충전기는 제외.
        if "-EQ" not in equip or row["zone_id"] not in {
                "IN", "M1", "M2", "M3", "M4", "M5", "BF", "S1", "S2", "S3", "S4", "Q1", "Q2", "Q3"}:
            continue
        state = row["state"]
        if state not in {"RUN", "IDLE", "STOP", "FAULT"}:
            raise ValueError(f"설비 상태 오류: {state}")
        group = f"Equip/{equip}"
        if group in groups:
            raise ValueError(f"중복 설비: {equip}")
        groups[group] = {"State": (state, "String"),
                         "CurrentBody": (_text(row["current_body_no"]), "String"),
                         "AlarmCode": (_text(row["alarm_code"]), "String")}
    for row in snapshot["lines"]:
        zone = _token(row["zone_id"])
        if row["state"] not in {"RUN", "STOP", "BLOCKED"}:
            raise ValueError("라인 상태 오류")
        group = f"Line/{zone}"
        if group in groups:
            raise ValueError("중복 라인")
        groups[group] = {"State": (row["state"], "String"),
                         "StopReason": (_text(row["stop_reason"]), "String")}
        if zone == "BF":
            occupied = _integer(row["occupied"], 0, 2 ** 31 - 1)
            capacity = _integer(row["capacity"], 1, 2 ** 31 - 1)
            if occupied > capacity:
                raise ValueError("BF 점유가 용량을 초과했다")
            groups[group].update(Occupied=(occupied, "Int32"), Capacity=(capacity, "Int32"))
    for row in snapshot["inventories"]:
        cell, kit = _token(row["cell_id"]), _token(row["kit_code"])
        group = f"Cells/{cell}/Kits/{kit}"
        if group in groups:
            raise ValueError("중복 키트 재고")
        # 코어의 음수 허용 시험 모드를 그대로 관측한다. 정책 변경은 별도.
        groups[group] = {"Stock": (_integer(row["stock"], -(2 ** 31), 2 ** 31 - 1), "Int32")}
    sim_time = snapshot["sim_time_s"]
    if isinstance(sim_time, bool) or not isinstance(sim_time, (float, int)) or not math.isfinite(sim_time) or sim_time < 0:
        raise ValueError("유효한 sim_time_s가 필요하다")
    groups["Factory"] = {"SimTime": (float(sim_time), "Double"),
                         "OutCount": (_integer(snapshot["out_count"], 0, 2 ** 64 - 1), "UInt64")}
    return groups


class OpcUaStateServer:
    def __init__(self, snapshot, endpoint=DEFAULT_ENDPOINT, namespace_uri=NAMESPACE_URI, event_buffer_size=256, preview_only=True):
        url = urlparse(endpoint)
        if url.scheme != "opc.tcp" or not url.hostname or not url.port:
            raise ValueError("포트가 포함된 opc.tcp endpoint가 필요하다")
        if not isinstance(namespace_uri, str) or not namespace_uri:
            raise ValueError("namespace URI가 필요하다")
        self.endpoint, self.namespace_uri = endpoint, namespace_uri
        self.preview_only = bool(preview_only)
        self.groups = project(snapshot)
        self.server = Server()
        self.nodes, self.folders = {}, {}
        self.revisions = {group: 1 for group in self.groups}
        self.initial_time = self._observation_time(snapshot)
        self.events = EventBuffer(event_buffer_size)
        self.elapsed = 0.0
        self.beat = 0
        self.lock = asyncio.Lock()
        self.started = False
        self.failed = False

    def node_id(self, path):
        return ua.NodeId(path.replace("/", "."), self.idx)

    async def _folder(self, path):
        if path in self.folders:
            return self.folders[path]
        parent_path, _, name = path.rpartition("/")
        parent = await self._folder(parent_path) if parent_path else self.root
        folder = await parent.add_folder(self.node_id(path), ua.QualifiedName(name, self.idx))
        self.folders[path] = folder
        return folder

    async def _add(self, path, value, kind):
        parent, _, name = path.rpartition("/")
        folder = await self._folder(parent)
        node = await folder.add_variable(self.node_id(path), ua.QualifiedName(name, self.idx),
                                         ua.Variant(value, getattr(ua.VariantType, kind), is_array=isinstance(value, list)))
        # set_writable()을 호출하지 않는다. 외부 클라이언트는 읽기/구독만 가능.
        self.nodes[path] = node

    async def __aenter__(self):
        if self.started:
            raise RuntimeError("이미 시작된 서버다")
        await self.server.init()
        self.server.set_endpoint(self.endpoint)
        self.server.set_server_name("OnTrack production state preview")
        self.server.set_security_policy([ua.SecurityPolicyType.NoSecurity])
        self.server.set_identity_tokens([ua.AnonymousIdentityToken])
        self.idx = await self.server.register_namespace(self.namespace_uri)
        self.root = await self.server.nodes.objects.add_folder(
            self.node_id("OnTrackFactory"), ua.QualifiedName("OnTrackFactory", self.idx))
        for group, fields in self.groups.items():
            for name, (value, kind) in fields.items():
                await self._add(f"{group}/{name}", value, kind)
            await self._add(f"{group}/Revision", self.revisions[group], "UInt64")
            if group.startswith(("Equip/", "Line/")):
                await self._add(f"{group}/Snapshot", self._snapshot_json(group, fields, self.revisions[group], self.initial_time), "String")
                await self._write(f"{group}/Snapshot", self._snapshot_json(group, fields, self.revisions[group], self.initial_time), "String", self.initial_time)
        await self._add("Events/RunId", self.events.run_id, "String")
        await self._add("Events/LastSeq", self.events.last_seq, "UInt32")
        await self._add("Events/Buffer", self.events.rows, "String")
        await self._add("Server/Heartbeat", 0, "UInt32")
        await self._add("Server/PreviewOnly", self.preview_only, "Boolean")
        try:
            await self.server.start()
            self.started = True
        except BaseException:
            await self.server.stop()
            raise
        return self

    async def __aexit__(self, exc_type, exc, tb):
        if self.started:
            await self.server.stop()
            self.started = False

    async def _write(self, path, value, kind, observed_at):
        await self.nodes[path].write_value(ua.DataValue(
            Value=ua.Variant(value, getattr(ua.VariantType, kind), is_array=isinstance(value, list)), SourceTimestamp=observed_at))

    @staticmethod
    def _observation_time(snapshot):
        now = datetime.fromisoformat(snapshot["timestamp"])
        if now.tzinfo is None or now.utcoffset() is None:
            raise ValueError("시간대가 포함된 코어 시각이 필요하다")
        return now

    @staticmethod
    def _snapshot_json(group, fields, revision, timestamp):
        names = {"State": "state", "CurrentBody": "current_body_no", "AlarmCode": "alarm_code",
                 "StopReason": "stop_reason", "Occupied": "occupied", "Capacity": "capacity"}
        body = {"rev": revision, "t": timestamp.astimezone(
            timezone(timedelta(hours=9))).isoformat(timespec="milliseconds")}
        for name, (value, _) in fields.items():
            body[names[name]] = None if value == "" else value
        return json.dumps(body, ensure_ascii=False, allow_nan=False)

    async def append_events(self, events, start):
        async with self.lock:
            if not self.started or self.failed:
                raise RuntimeError("갱신 가능한 서버가 아니다")
            prepared = self.events.prepare(events, start)
            if prepared.last_seq == self.events.last_seq:
                return
            timestamp = datetime.now(timezone.utc)
            try:
                await self._write("Events/Buffer", prepared.rows, "String", timestamp)
                await self._write("Events/LastSeq", prepared.last_seq, "UInt32", timestamp)
                self.events = prepared
            except BaseException:
                self.failed = True
                raise

    async def update(self, snapshot, observed_at=None):
        projected = project(snapshot)  # 전체 필드를 검증한 뒤 쓴다
        if projected.keys() != self.groups.keys() or any(
                projected[g].keys() != self.groups[g].keys() for g in projected):
            raise ValueError("실행 중 노드 구성 변경 불가. 서버를 재시작한다")
        now = observed_at if observed_at is not None else self._observation_time(snapshot)
        if now.tzinfo is None or now.utcoffset() is None:
            raise ValueError("시간대가 포함된 관측 시각이 필요하다")
        async with self.lock:
            if not self.started or self.failed:
                raise RuntimeError("갱신 가능한 서버가 아니다")
            try:
                for group, fields in projected.items():
                    if fields == self.groups[group]:
                        continue
                    revision = self.revisions[group]
                    if revision >= 2 ** 64 - 1:
                        raise OverflowError("revision 상한 도달. 새로운 서버 실행이 필요하다")
                    for name, (value, kind) in fields.items():
                        await self._write(f"{group}/{name}", value, kind, now)
                    if group.startswith(("Equip/", "Line/")):
                        await self._write(f"{group}/Snapshot", self._snapshot_json(group, fields, revision + 1, now), "String", now)
                    await self._write(f"{group}/Revision", revision + 1, "UInt64", now)
                    self.revisions[group] = revision + 1
                    self.groups[group] = copy.deepcopy(fields)
            except BaseException:
                # 부분 갱신 실패 후 heartbeat를 계속 갱신해 정상을 표시하지 않는다.
                self.failed = True
                raise

    async def heartbeat(self, wall_elapsed):
        if not isinstance(wall_elapsed, (int, float)) or isinstance(wall_elapsed, bool) or not math.isfinite(wall_elapsed) or wall_elapsed < 0:
            raise ValueError("유효한 실제 경과 시간이 필요하다")
        async with self.lock:
            if not self.started or self.failed:
                raise RuntimeError("갱신 가능한 서버가 아니다")
            self.elapsed += wall_elapsed
            whole = int(self.elapsed + 1e-9)
            if whole:
                self.elapsed = max(0.0, self.elapsed - whole)
                self.beat = (self.beat + whole) % (2 ** 32)
                await self._write("Server/Heartbeat", self.beat, "UInt32", datetime.now(timezone.utc))
