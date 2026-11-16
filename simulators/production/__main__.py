"""생산 시뮬레이터(T3-18).

  cd simulators
  python -m production --dry-run --spec CARGO --qty 2          # 코어만(브로커 없음)
  python -m production --host localhost --port 1883            # MQTT: plan/released·fms/task 를 받고 계약 메시지를 낸다
  python -m production ... --fault S2-EQ1@120+300              # 고장 시연(120초에 고장, 300초 뒤 복구). 옵션 설명은 --help
"""
import argparse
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
    p = argparse.ArgumentParser(prog="production", description="생산 시뮬레이터(T3-18). OPC UA 출력(P2)은 아직 없다.")
    p.add_argument("--dry-run", action="store_true", help="브로커 없이 코어를 돌려 DAS 가 만들 메시지를 화면에 출력")
    p.add_argument("--output", choices=["mqtt", "opcua"], default="mqtt",
                   help="출력 방식. mqtt = 계약 메시지를 MQTT 로 직접(설비 DAS 가 없는 동안 통합 시험용 임시). "
                        "opcua = OPC UA 노드에 쓰고 설비 DAS 가 토픽으로 바꾼다(아직 없음, P2). DAS 를 붙이면 opcua 로 바꾼다")
    p.add_argument("--host", default=os.environ.get("MQTT_HOST", "localhost"))
    p.add_argument("--port", type=int, default=int(os.environ.get("MQTT_PORT", "1883")))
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
    if a.output == "opcua":
        p.error("--output opcua 는 아직 없다(P2: OPC UA 서버와 노드 이름 확정 필요). 지금은 --output mqtt")
    from production.app import ProductionRunner  # paho-mqtt 는 실행할 때만 필요
    master = masterdata.load(a.master_data)
    factory = Factory(master, datetime.now(KST), seed=a.seed, ng_rate=a.ng_rate, enforce_stock=a.enforce_stock)
    try:
        options.schedule(factory, a.fault, a.supply, a.stock)
    except ValueError as e:
        p.error(str(e))
    stop = threading.Event()
    signal.signal(signal.SIGINT, lambda *_: stop.set())
    signal.signal(signal.SIGTERM, lambda *_: stop.set())
    logging.getLogger("production-sim").warning(
        "설비 DAS 가 없어 이 프로그램이 vehicle/event·equip·line 메시지를 MQTT 로 직접 낸다(통합 시험용 임시 출력)")
    ProductionRunner(ProductionNode(factory), a.host, a.port).run(a.time_scale, stop)
    return 0


if __name__ == "__main__":
    sys.exit(main())
