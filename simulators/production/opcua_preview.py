"""상태 노드 연결 시험 전용. MQTT/FMS/실물 장비를 사용하지 않는다.

  cd simulators
  python -m production.opcua_preview --spec CARGO --qty 1 --duration 30
"""
import argparse
import asyncio
import logging
import math
from datetime import datetime, timezone

from common import masterdata
from production.factory import Factory
from production.dryrun import StubAgv
from production import options


def positive(value):
    number = float(value)
    if not math.isfinite(number) or number <= 0:
        raise argparse.ArgumentTypeError("유한한 양수가 필요하다")
    return number


async def run_preview(args):
    from production.opcua_state import OpcUaStateServer
    master = masterdata.load(args.master_data)
    factory = Factory(master, datetime.now(timezone.utc), seed=args.seed, enforce_stock=args.enforce_stock)
    if args.spec:
        if args.qty < 1:
            raise ValueError("qty는 1 이상이어야 한다")
        factory.apply_plan("OPCUA-PREVIEW", 1, [{"seq": 1, "spec": args.spec, "qty": args.qty,
                                                 "planned_start": None, "priority": 0}])
    options.schedule(factory, args.fault, args.supply, args.stock)
    agv = StubAgv(factory)
    log = logging.getLogger("opcua-preview")
    log.warning("상태 연결 시험용: 가짜 AGV, MQTT 출력/구독 없음, 사건은 시험 버퍼에만 제공, S1-EQ 상태도 가상값")
    async with OpcUaStateServer(factory.observation_snapshot(), endpoint=args.endpoint) as server:
        loop = asyncio.get_running_loop()
        started = last = loop.time()
        log.info("접속: %s namespace=%s", args.endpoint, server.namespace_uri)
        while True:
            await asyncio.sleep(0.1)
            now = loop.time()
            wall, last = now - last, now
            factory.tick(wall * args.time_scale)
            # 미리보기의 가짜 운송만 처리. 사건 버퍼/DAS 생산 연동이 아니다.
            events = factory.drain()
            agv.see(events)
            agv.act()
            events += factory.drain()
            await server.append_events(events, factory.start)
            await server.update(factory.observation_snapshot())
            await server.heartbeat(wall)
            if args.duration is not None and now - started >= args.duration:
                break
    return factory.produced


def main(argv=None):
    parser = argparse.ArgumentParser(description="OPC UA 설비별 상태 노드 미리보기(전체 생산 출력 아님)")
    parser.add_argument("--endpoint", default="opc.tcp://127.0.0.1:4840/ontrack/")
    parser.add_argument("--master-data", default=None)
    parser.add_argument("--spec", choices=["CARGO", "PASSENGER", "WAV", "CHASSIS"], default=None,
                        help="명시하면 시험 계획과 가짜 AGV 사용. 생략하면 초기 상태 유지")
    parser.add_argument("--qty", type=int, default=1)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--time-scale", type=positive, default=1.0)
    parser.add_argument("--duration", type=positive, default=None, help="실제 실행 초. 생략하면 Ctrl+C까지")
    options.add_arguments(parser)
    args = parser.parse_args(argv)
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    logging.getLogger("asyncua").setLevel(logging.WARNING)
    try:
        asyncio.run(run_preview(args))
    except KeyboardInterrupt:
        return 0
    except ImportError as exc:
        parser.exit(2, f"OPC UA 의존성 설치 필요: pip install -r simulators/requirements-opcua.txt ({exc})\n")
    except ValueError as exc:
        parser.error(str(exc))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
