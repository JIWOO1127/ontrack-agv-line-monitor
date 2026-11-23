"""AGV 시뮬레이터. 실행: cd simulators && python -m agv --host localhost --port 1883"""
import argparse
import logging
import math
import os
import signal
import sys
import threading

from agv.app import run
from common import masterdata


def parse_drop(text):
    """AGV-B02@30 → ("AGV-B02", 30.0)"""
    agv_id, _, sec = text.partition("@")
    if not agv_id or not sec:
        raise argparse.ArgumentTypeError("AGV-B02@30 처럼 쓴다(30초 뒤에 통신을 끊음)")
    try:
        at = float(sec)
    except ValueError:
        raise argparse.ArgumentTypeError("시각은 0 이상의 유한한 초여야 한다")
    if not math.isfinite(at) or at < 0:
        raise argparse.ArgumentTypeError("시각은 0 이상의 유한한 초여야 한다")
    return agv_id, at


def main(argv=None):
    p = argparse.ArgumentParser(prog="agv", description="AGV 시뮬레이터(VDA 5050). AGV 대수는 기준정보 AGV 시트의 행 수.")
    p.add_argument("--host", default=os.environ.get("MQTT_HOST", "localhost"))
    p.add_argument("--port", type=int, default=int(os.environ.get("MQTT_PORT", "1883")))
    p.add_argument("--master-data", default=str(masterdata.LOOP_DIR),
                   help="기준정보 폴더(기본: docs/design/master-data-loop, T3-115)")
    p.add_argument("--kind", action="append", help="이 종류만 켠다(차체, 부품). 여러 번 쓸 수 있다. 기본: 전부")
    p.add_argument("--disable", action="append", default=[], metavar="AGV_ID", help="이 AGV 는 켜지 않는다(1대 끄기)")
    p.add_argument("--drop", action="append", default=[], type=parse_drop, metavar="AGV_ID@초",
                   help="켠 뒤 N초에 이 AGV 의 통신을 끊는다(통신 끊김 시험). 예: AGV-B02@30")
    p.add_argument("--recover", action="append", default=[], type=parse_drop, metavar="AGV_ID@초",
                   help="--drop한 로봇을 같은 메모리로 복귀. 예: AGV-B02@45. 취소 확인 전 기존 주문 재개 안 함")
    p.add_argument("--handling-mode", choices=["auto", "explicit"], default="explicit",
                   help="explicit(기본, T3-115): pick/drop 액션으로만 취급. auto: 액션/미확정 경로가 없는 기존 주문에 한해 위치 기반 취급")
    p.add_argument("--dwell-sec", type=float, default=5.0, help="싣고 내리느라 서 있는 시간(초). 기본 5")
    p.add_argument("--battery", type=float, default=100.0, help="처음 배터리 %%")
    p.add_argument("--time-scale", type=float, default=1.0, help="시간 배속(주행·정지 시간만 빨라진다. state 주기는 그대로)")
    p.add_argument("-v", "--verbose", action="store_true")
    a = p.parse_args(argv)
    if not math.isfinite(a.dwell_sec) or a.dwell_sec < 0:
        p.error("dwell-sec은 0 이상의 유한한 초여야 한다")
    if not math.isfinite(a.time_scale) or a.time_scale <= 0:
        p.error("time-scale은 양의 유한한 수여야 한다")
    logging.basicConfig(level=logging.DEBUG if a.verbose else logging.INFO,
                        format="%(asctime)s %(levelname)s %(message)s")
    master = masterdata.load(a.master_data)
    known = {s.agv_id for s in master.agvs}
    unknown = [x for x in a.disable + [d[0] for d in a.drop+a.recover] if x not in known]
    if unknown:
        p.error(f"기준정보에 없는 AGV: {unknown}")
    drops, recoveries = dict(a.drop), dict(a.recover)
    if any(at < 0 for _, at in a.drop+a.recover):
        p.error("drop/recover 시각은 0 이상이어야 한다")
    if any(agv not in drops or at <= drops[agv] for agv, at in recoveries.items()):
        p.error("recover는 같은 AGV의 drop 이후 시각이어야 한다")
    stop = threading.Event()
    signal.signal(signal.SIGINT, lambda *_: stop.set())
    signal.signal(signal.SIGTERM, lambda *_: stop.set())
    logging.getLogger("agv-sim").info("broker=%s:%s agvs=%s", a.host, a.port,
                                      [s.agv_id for s in master.agvs if s.agv_id not in a.disable])
    run(master, a.host, a.port, kinds=set(a.kind) if a.kind else None, disabled=set(a.disable),
        drops=drops, recoveries=recoveries, handling_mode=a.handling_mode,
        dwell_sec=a.dwell_sec, battery=a.battery, time_scale=a.time_scale, stop_event=stop)
    return 0


if __name__ == "__main__":
    sys.exit(main())
