"""생산 시뮬레이터(T3-18).

  cd simulators
  python -m production --dry-run --spec CARGO --qty 2          # 코어만(브로커 없음)
  python -m production --host localhost --port 1883            # MQTT 입력 → OPC UA 출력. 실물 상태 수신 전 해당 공정 대기
  python -m production ... --fault S2-EQ1@120+300              # 고장 시연(120초에 고장, 300초 뒤 복구). 옵션 설명은 --help
"""
import argparse
import asyncio
import math
import logging
import os
import signal
import sys
import threading
from datetime import datetime

from common import masterdata
from production import dryrun, options
from production.contract import KST
from production.factory import Factory
from production.node import ProductionNode


def main(argv=None):
    p = argparse.ArgumentParser(prog="production", description="생산 시뮬레이터: OPC UA 출력과 MQTT 입력")
    p.add_argument("--dry-run", action="store_true", help="브로커 없이 코어를 돌려 DAS 가 만들 메시지를 화면에 출력")
    p.add_argument("--output", choices=["mqtt", "opcua"], default="opcua",
                   help="출력 방식. mqtt = 계약 메시지를 MQTT 로 직접(설비 DAS 가 없는 동안 통합 시험용 임시). "
                        "opcua = 기본값. 설비별 Snapshot과 사건 버퍼를 DAS가 읽는다")
    p.add_argument("--host", default=os.environ.get("MQTT_HOST", "localhost"))
    p.add_argument("--port", type=int, default=int(os.environ.get("MQTT_PORT", "1883")))
    p.add_argument("--opcua-endpoint", default="opc.tcp://127.0.0.1:4840/ontrack/")
    p.add_argument("--mqtt-client-id", default="production-sim-opcua")
    p.add_argument("--duration", type=float, default=None, help="실제 실행 초. 생략하면 종료 신호까지")
    p.add_argument("--standalone", action="store_true",
                   help="실물 없는 OPC UA 단독 시험: 최초 실물 상태 수신 전 진행 허용. 수신 후 단절은 정지")
    p.add_argument("--master-data", default=None, help="기준정보 폴더(기본: docs/design/master-data)")
    p.add_argument("--seed", type=int, default=0, help="같은 seed 면 같은 결과")
    p.add_argument("--ng-rate", type=float, default=0.0, help="판정(셀·Q1~Q3)이 NG 일 확률 0~1")
    p.add_argument("--time-scale", type=float, default=1.0,
                   help="시간 배속(공정 시간만 빨라진다. 설비 상태 재전송과 메시지 ts 는 실제 시각 그대로)")
    p.add_argument("--spec", default="CARGO", help="(dry-run) CARGO | PASSENGER | WAV | CHASSIS")
    p.add_argument("--qty", type=int, default=1, help="(dry-run) 대수")
    p.add_argument("--pickup-delay", type=float, default=20.0, help="(dry-run 가짜 AGV) 도착 후 싣기까지 초")
    p.add_argument("--transit", type=float, default=30.0, help="(dry-run 가짜 AGV) 싣고 내려놓기까지 초")
    p.add_argument("-v", "--verbose", action="store_true")
    options.add_arguments(p)
    a = p.parse_args(argv)
    logging.basicConfig(level=logging.DEBUG if a.verbose else logging.INFO,
                        format="%(asctime)s %(levelname)s %(message)s")
    if a.dry_run:
        done = dryrun.run(a.spec, a.qty, a.seed, a.ng_rate, pickup_delay=a.pickup_delay, transit=a.transit)
        return 0 if done == a.qty else 1
    if not math.isfinite(a.time_scale) or a.time_scale <= 0:
        p.error("time-scale은 유한한 양수여야 한다")
    if a.output == "opcua" and a.time_scale != 1.0:
        p.error("실물 상태/실제 ts 연동 OPC UA 모드는 time-scale=1만 허용한다. 배속은 opcua_preview에서 시험한다")
    if a.duration is not None and (not math.isfinite(a.duration) or a.duration <= 0):
        p.error("duration은 양의 실제 초여야 한다")
    if a.standalone and a.output != "opcua":
        p.error("standalone은 OPC UA 단독 시험 옵션이다")
    logging.getLogger("asyncua").setLevel(logging.WARNING)
    master = masterdata.load(a.master_data)
    factory = Factory(master, datetime.now(KST), seed=a.seed, ng_rate=a.ng_rate, enforce_stock=a.enforce_stock)
    try:
        options.schedule(factory, a.fault, a.supply, a.stock)
    except ValueError as e:
        p.error(str(e))
    stop = threading.Event()
    previous_signals = {sig: signal.getsignal(sig) for sig in (signal.SIGINT, signal.SIGTERM)}
    signal.signal(signal.SIGINT, lambda *_: stop.set())
    signal.signal(signal.SIGTERM, lambda *_: stop.set())
    try:
        node = ProductionNode(factory, require_equipment=a.output == "opcua" and not a.standalone)
        if a.output == "opcua":
            logging.getLogger("production-sim").info(
                "실물 입력 정책: %s",
                "단독 시험: 최초 미수신 진행 허용" if a.standalone else "S1-PLC1/Q-CV1 최초 유효 상태 전 해당 공정 대기")
        if a.output == "opcua":
            try:
                from production.opcua_runtime import MqttInput, OpcUaRunner
            except ImportError as exc:
                p.error(f"OPC UA 의존성 설치 필요: requirements.txt와 requirements-opcua.txt ({exc})")
            transport = MqttInput(node.subscriptions, a.host, a.port, client_id=a.mqtt_client_id)
            asyncio.run(OpcUaRunner(node, transport, endpoint=a.opcua_endpoint).run(stop, a.duration))
        else:
            from production.app import ProductionRunner
            if a.duration is not None:
                p.error("duration은 OPC UA 모드에서 지원한다")
            logging.getLogger("production-sim").warning(
                "시험용 직접 MQTT 출력. DAS와 동시에 같은 토픽을 발행하지 않는다")
            ProductionRunner(node, a.host, a.port).run(a.time_scale, stop)
    finally:
        for sig, handler in previous_signals.items():
            signal.signal(sig, handler)
    return 0


if __name__ == "__main__":
    sys.exit(main())
