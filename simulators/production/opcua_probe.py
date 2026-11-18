"""상태 노드 실제 읽기 도구. 생산/FMS/MQTT 명령을 전송하지 않는다."""
import argparse
import asyncio
import json
import logging

from production.opcua_events import event_message_id


async def read_equipment(client, namespace_index, equip_id):
    from asyncua import ua
    from production.opcua_state import _token
    _token(equip_id)
    raw = await client.get_node(ua.NodeId(f"Equip.{equip_id}.Snapshot", namespace_index)).read_value()
    body = json.loads(raw)
    if not isinstance(body, dict) or not isinstance(body.get("rev"), int) or body["rev"] < 1:
        raise ValueError("유효한 설비 Snapshot이 아니다")
    return {"equip_id": equip_id, **body}


async def read_events(client, namespace_index, previous_run_id=None, last_seq=0, attempts=5):
    from asyncua import ua
    if isinstance(last_seq, bool) or not isinstance(last_seq, int) or last_seq < 0:
        raise ValueError("마지막 seq는 0 이상 정수여야 한다")
    def node(name):
        return client.get_node(ua.NodeId(f"Events.{name}", namespace_index))
    for _ in range(attempts):
        run_before, seq_before = await client.read_values([node("RunId"), node("LastSeq")])
        raw = await node("Buffer").read_value()
        run_after, seq_after = await client.read_values([node("RunId"), node("LastSeq")])
        if (run_before, seq_before) != (run_after, seq_after):
            await asyncio.sleep(0)
            continue
        cursor = last_seq if previous_run_id == run_after else 0
        if cursor > seq_after:
            raise ValueError("동일 RunId의 저장 순번이 서버보다 크다")
        rows = [json.loads(value) for value in raw]
        # 다음 Buffer가 LastSeq보다 먼저 보일 수 있으므로 확인된 watermark까지만 읽는다.
        rows = [row for row in rows if cursor < row["seq"] <= seq_after]
        gap = bool(rows and rows[0]["seq"] > cursor + 1)
        if not rows and cursor < seq_after:
            gap = True
        for index, row in enumerate(rows):
            if index and row["seq"] != rows[index - 1]["seq"] + 1:
                gap = True
        return {"run_id": run_after, "last_seq": seq_after, "gap": gap, "events": rows}
    raise RuntimeError("변경 중인 사건 버퍼를 안정적으로 읽지 못했다. 다시 시도한다")


async def probe(endpoint, equipments, include_events=False, run_id=None, last_seq=0):
    from asyncua import Client, ua
    from production.opcua_state import NAMESPACE_URI
    async with Client(endpoint) as client:
        idx = await client.get_namespace_index(NAMESPACE_URI)
        results = [await read_equipment(client, idx, equip) for equip in equipments]
        beat = await client.get_node(ua.NodeId("Server.Heartbeat", idx)).read_value()
        result = {"endpoint": endpoint, "namespace_uri": NAMESPACE_URI, "namespace_index": idx,
                "preview_only": await client.get_node(ua.NodeId("Server.PreviewOnly", idx)).read_value(),
                "heartbeat": beat, "equipments": results}
        if include_events:
            result["events"] = await read_events(client, idx, run_id, last_seq)
        return result


def main(argv=None):
    parser = argparse.ArgumentParser(description="OPC UA 설비별 상태 읽기 연결 시험")
    parser.add_argument("--endpoint", default="opc.tcp://127.0.0.1:4840/ontrack/")
    parser.add_argument("--equipment", action="append", default=None)
    parser.add_argument("--events", action="store_true", help="시험용 사건 문자열 배열도 읽는다")
    parser.add_argument("--run-id", default=None)
    parser.add_argument("--last-seq", type=int, default=0)
    args = parser.parse_args(argv)
    logging.basicConfig(level=logging.WARNING)
    result = asyncio.run(probe(args.endpoint, args.equipment or ["S2-EQ1", "S2-EQ2"], args.events, args.run_id, args.last_seq))
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
