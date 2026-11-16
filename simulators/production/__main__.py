"""생산 시뮬레이터. 지금은 --dry-run(코어만, 브로커·OPC UA 없음)만 된다.

실행: cd simulators && python -m production --dry-run --spec CARGO --qty 2
"""
import argparse
import sys

from production import dryrun


def main(argv=None):
    p = argparse.ArgumentParser(prog="production", description="생산 시뮬레이터(T3-18). 코어(P1)만 구현됨.")
    p.add_argument("--dry-run", action="store_true", help="브로커 없이 코어를 돌려 DAS 가 만들 메시지를 화면에 출력")
    p.add_argument("--spec", default="CARGO", help="CARGO | PASSENGER | WAV | CHASSIS")
    p.add_argument("--qty", type=int, default=1)
    p.add_argument("--seed", type=int, default=0, help="같은 seed 면 같은 결과")
    p.add_argument("--ng-rate", type=float, default=0.0, help="판정(셀·Q1~Q3)이 NG 일 확률 0~1")
    p.add_argument("--pickup-delay", type=float, default=20.0, help="(dry-run 가짜 AGV) 도착 후 싣기까지 초")
    p.add_argument("--transit", type=float, default=30.0, help="(dry-run 가짜 AGV) 싣고 내려놓기까지 초")
    a = p.parse_args(argv)
    if not a.dry_run:
        p.error("MQTT·OPC UA 출력(P2)은 아직 없다. --dry-run 으로 코어를 확인할 수 있다")
    done = dryrun.run(a.spec, a.qty, a.seed, a.ng_rate, pickup_delay=a.pickup_delay, transit=a.transit)
    return 0 if done == a.qty else 1


if __name__ == "__main__":
    sys.exit(main())
