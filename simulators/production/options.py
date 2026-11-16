"""고장·결품(S14) 시연용 명령줄 옵션을 읽어 공장에 예약한다. 시각은 모두 시뮬레이션 시작 후 초.

  --fault S2-EQ1@120+300       120초에 S2-EQ1 고장, 300초 동안(= 420초에 복구). 복구 없이 계속이면 +0
  --supply S2:KIT-S2@600+5     600초에 S2 셀에 KIT-S2 5개 공급
  --stock S2:KIT-S2=0          처음 재고를 바꾼다
  --enforce-stock              재고가 없으면 셀이 시작하지 못한다(결품)
"""
import argparse


def parse_fault(text):
    equip, _, rest = text.partition("@")
    at, _, dur = rest.partition("+")
    if not equip or not at:
        raise argparse.ArgumentTypeError("S2-EQ1@120+300 처럼 쓴다(120초에 고장, 300초 동안. 계속이면 +0)")
    try:
        return equip, float(at), float(dur or 0)
    except ValueError:
        raise argparse.ArgumentTypeError("시각은 숫자(초)로 쓴다")


def parse_supply(text):
    head, _, rest = text.partition("@")
    zone, _, kit = head.partition(":")
    at, _, qty = rest.partition("+")
    if not (zone and kit and at and qty):
        raise argparse.ArgumentTypeError("S2:KIT-S2@600+5 처럼 쓴다(600초에 5개 공급)")
    try:
        return zone, kit, float(at), int(qty)
    except ValueError:
        raise argparse.ArgumentTypeError("시각은 초, 개수는 정수로 쓴다")


def parse_stock(text):
    head, _, n = text.partition("=")
    zone, _, kit = head.partition(":")
    if not (zone and kit and n):
        raise argparse.ArgumentTypeError("S2:KIT-S2=0 처럼 쓴다")
    try:
        return zone, kit, int(n)
    except ValueError:
        raise argparse.ArgumentTypeError("개수는 정수로 쓴다")


def add_arguments(parser):
    parser.add_argument("--fault", action="append", default=[], type=parse_fault, metavar="설비@초+초",
                        help="설비 고장 예약. 예: S2-EQ1@120+300")
    parser.add_argument("--supply", action="append", default=[], type=parse_supply, metavar="셀:키트@초+개수",
                        help="키트 공급 예약. 예: S2:KIT-S2@600+5")
    parser.add_argument("--stock", action="append", default=[], type=parse_stock, metavar="셀:키트=개수",
                        help="처음 재고. 예: S2:KIT-S2=0")
    parser.add_argument("--enforce-stock", action="store_true", help="재고가 없으면 셀이 시작하지 못한다(결품)")


def schedule(factory, faults=(), supplies=(), stocks=()):
    """예약한다. 없는 설비·셀이면 ValueError(시작할 때 바로 알 수 있게)."""
    for zone, kit, n in stocks:
        if zone not in factory.m.zones:
            raise ValueError(f"없는 구역 {zone}")
        factory.stock[(zone, kit)] = n
    for equip, at, dur in faults:
        if equip not in factory._zone_of:
            raise ValueError(f"없는 설비 {equip}")
        factory.at(at, lambda e=equip: factory.inject_fault(e))
        if dur > 0:
            factory.at(at + dur, lambda e=equip: factory.recover(e))
    for zone, kit, at, qty in supplies:
        if zone not in factory.m.zones:
            raise ValueError(f"없는 구역 {zone}")
        factory.at(at, lambda z=zone, k=kit, q=qty: factory.supply_kit(z, k, q))
