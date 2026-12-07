"""부하 기준선 측정 보조: 거짓 통신 끊김, 사건 유실·중복을 센다 (docs/measure/loadtest-baseline.md).

tools/loadtest/analyze.py가 세지 않는 두 지표를 같은 방법으로 다시 잴 수 있게 남긴다.
DB는 SELECT만 한다. Python DB 라이브러리를 넣지 않으려고 `docker exec <container> psql`을 쓴다
(컨테이너 안 로컬 접속이라 비밀번호를 넘기지 않는다).

두 가지 명령이 있다.

  watch: 측정 내내 1초마다 상태 표 3개에서 COMM_LOST인 ID를 읽고, 바뀐 것만 comm.csv에 적는다.
         python docs/measure/loadtest_count.py watch --out <결과>/session --seconds 2700
         comm.csv  = epoch,change,kind,id   (change: = 시작 때 이미, + 들어감, - 나옴. kind: E 설비, L 라인 구역, A AGV)
         comm-stats.csv = epoch,queries     (쿼리 1개/초 = 커밋 1개/초. 커밋/s 계산 때 뺀다)

  count: 단계 하나의 구간을 세어 JSON으로 출력한다. 모든 단계가 끝나고 backend 밀림이 풀린 뒤 실행한다.
         python docs/measure/loadtest_count.py count --comm <결과>/session/comm.csv --from <epoch> --to <epoch>
                --devices <단계>/devices.csv --sent-dir <단계> --recorder <결과>/session/events.jsonl

세는 기준
- 거짓 통신 끊김: 단계 구간 [시작+grace, 끝] 안에서, 그 단계에 메시지를 보내고 있던 장비가 COMM_LOST로 "들어간" 횟수.
  보내고 있던 장비 = 진짜 장비 전부(ID가 LT###-로 시작하지 않음) + 그 단계 devices.csv의 복제 장비.
  진짜·복제를 나눠 센다. 앞 단계에서 멈춘 복제 장비는 넣지 않는다.
- 단계 뒤 묶음: 발생기를 멈춘 뒤 (끝, 끝+after] 안의 COMM_LOST 진입. 복제는 멈췄으니 정상이고, 진짜 장비는 0이어야 한다.
- 교차 확인(참고): 같은 구간의 equipment_event(to_state=COMM_LOST, at)와 alert(type=COMM_LOST, opened_at) 행 수.
- 사건 유실: 보낸 사건의 msg_id 중 DB에 없는 수. analyze.reconcile로 대조한다.
  · 진짜 공장 사건: 기록용 구독자(recorder.py, QoS 1)가 구간 안에 받은 vehicle/event, equip/+/event, fms/task,
    fms/assignment의 msg_id(복제 아님) ↔ work_order_event, equip_event_message, fms_task_event, fms_task_assignment.
  · 복제 사건: 발생기 events-w*.csv에서 발행이 접수된 것(rc=0)의 msg_id ↔ equip_event_message.
- 사건 중복: (a) 표 하나 안에서 같은 msg_id가 2행 이상인 수(msg_id UNIQUE라 0이어야 함, 그래도 확인),
  (b) 보낸 msg_id 하나가 사건 표 두 곳 이상에 저장된 수. 참고로 구독자가 같은 msg_id를 두 번 받은 수(브로커 재전송)도 적는다.
"""

from __future__ import annotations

import argparse
import csv
import json
import subprocess
import sys
import time
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools" / "loadtest"))
from analyze import reconcile  # noqa: E402  (저장소의 부하 도구를 그대로 쓴다)
from loadgen import is_replica  # noqa: E402

EVENT_TABLES = ("work_order_event", "equip_event_message", "fms_task_event", "fms_task_assignment")
END = "__END__"
WATCH_SQL = ("SELECT 'E', equip_id FROM equipment_state WHERE state = 'COMM_LOST' "
             "UNION ALL SELECT 'L', zone_id FROM line_state WHERE state = 'COMM_LOST' "
             "UNION ALL SELECT 'A', agv_id FROM agv_state WHERE comm_lost;\n"
             f"\\echo {END}\n")


def psql_cmd(container: str, db: str, user: str) -> list[str]:
    return ["docker", "exec", "-i", container, "psql", "-U", user, "-d", db, "-X", "-q", "-A", "-t", "-F", ","]


def query(args, sql: str) -> list[list[str]]:
    """SELECT 하나를 실행해 줄마다 필드 목록을 돌려준다. 값은 SQL에 이어 붙이지 않는다(고정 쿼리만 씀)."""
    out = subprocess.run(psql_cmd(args.container, args.db, args.user), input=sql, capture_output=True,
                         text=True, encoding="utf-8", check=True).stdout
    return [line.split(",") for line in out.splitlines() if line]


# ---------- watch ----------

def watch(args) -> int:
    args.out.mkdir(parents=True, exist_ok=True)
    psql = subprocess.Popen(psql_cmd(args.container, args.db, args.user), stdin=subprocess.PIPE,
                            stdout=subprocess.PIPE, text=True, encoding="utf-8", bufsize=1)
    prev: set[tuple[str, str]] | None = None
    queries = 0
    tick = time.time()
    end = tick + args.seconds
    with (args.out / "comm.csv").open("a", encoding="utf-8") as f, \
            (args.out / "comm-stats.csv").open("a", encoding="utf-8") as st:
        f.write("epoch,change,kind,id\n")
        st.write("epoch,queries\n")
        while tick < end:
            psql.stdin.write(WATCH_SQL)
            psql.stdin.flush()
            cur: set[tuple[str, str]] = set()
            while (line := psql.stdout.readline()) != "":
                line = line.rstrip("\n")
                if line == END:
                    break
                if "," in line:
                    k, i = line.split(",", 1)
                    cur.add((k, i))
            else:
                print("psql가 끝났다", file=sys.stderr)
                return 1
            queries += 1
            now = time.time()
            if prev is None:
                f.writelines(f"{now:.3f},=,{k},{i}\n" for k, i in sorted(cur))
            else:
                f.writelines(f"{now:.3f},+,{k},{i}\n" for k, i in sorted(cur - prev))
                f.writelines(f"{now:.3f},-,{k},{i}\n" for k, i in sorted(prev - cur))
            prev = cur
            st.write(f"{now:.3f},{queries}\n")
            f.flush()
            st.flush()
            tick += 1.0
            if time.time() > tick:          # 쿼리가 1초를 넘으면 밀린 칸을 건너뛴다
                tick = time.time()
            time.sleep(max(0.0, tick - time.time()))
    psql.stdin.close()
    psql.wait(timeout=10)
    return 0


# ---------- count: 순수 함수 (DB 없이 시험 가능) ----------

def comm_entries(rows: list[dict], t_from: float, t_to: float, active: set[str] | None) -> dict:
    """comm.csv 줄 중 구간 안의 COMM_LOST 진입(+)을 진짜/복제로 센다. active가 있으면 복제는 그 안의 것만."""
    real, replica = [], []
    for r in rows:
        if r["change"] != "+" or not (t_from <= float(r["epoch"]) <= t_to):
            continue
        if is_replica(r["id"]):
            if active is None or r["id"] in active:
                replica.append(r)
        else:
            real.append(r)
    return {"real": len(real), "replica": len(replica),
            "real_examples": [[float(r["epoch"]), r["kind"], r["id"]] for r in real[:10]]}


def duplicates_across(sent: set[str], per_table: dict[str, set[str]]) -> int:
    """보낸 msg_id 하나가 사건 표 두 곳 이상에 있는 수."""
    c = Counter(m for ids in per_table.values() for m in ids if m in sent)
    return sum(1 for n in c.values() if n > 1)


def read_recorder(path: Path, t_from: float, t_to: float) -> tuple[list[str], int, int]:
    """구간 안에 받은 진짜 공장 사건 msg_id 목록, 같은 msg_id를 두 번 이상 받은 수, 형식 오류 수."""
    ids, errors = [], 0
    with path.open(encoding="utf-8") as f:
        for line in f:
            r = json.loads(line)
            if not (t_from <= r["recv"] <= t_to) or r.get("replica"):
                continue
            if r.get("msg_id"):
                ids.append(r["msg_id"])
            else:
                errors += 1
    redelivered = sum(1 for n in Counter(ids).values() if n > 1)
    return ids, redelivered, errors


def read_sent(sent_dir: Path) -> tuple[list[str], int]:
    """발생기 events-w*.csv: 발행이 접수된(rc=0) msg_id 목록과 접수 안 된 수."""
    ok, failed = [], 0
    for p in sorted(sent_dir.glob("events-w*.csv")):
        with p.open(encoding="utf-8", newline="") as f:
            for r in csv.DictReader(f):
                if r["rc"] == "0":
                    ok.append(r["msg_id"])
                else:
                    failed += 1
    return ok, failed


# ---------- count: DB ----------

def db_msg_ids(args) -> dict[str, set[str]]:
    return {t: {r[0] for r in query(args, f"SELECT msg_id FROM {t};")} for t in EVENT_TABLES}  # 표 이름은 위 상수만


def db_dup_in_table(args) -> dict[str, int]:
    return {t: int(query(args, f"SELECT count(*) FROM (SELECT msg_id FROM {t} GROUP BY msg_id HAVING count(*) > 1) d;")[0][0])
            for t in EVENT_TABLES}


def db_history(args, t_from: float, t_to: float) -> dict:
    """교차 확인용 이력 표 행 수. 구간 값은 float로 검사한 숫자만 넣는다."""
    a, b = float(t_from), float(t_to)
    eq = query(args, "SELECT equip_id FROM equipment_event WHERE to_state = 'COMM_LOST' "
                     f"AND at BETWEEN to_timestamp({a}) AND to_timestamp({b});")
    al = query(args, "SELECT target_kind, target FROM alert WHERE type = 'COMM_LOST' "
                     f"AND opened_at BETWEEN to_timestamp({a}) AND to_timestamp({b});")
    count = lambda ids: {"real": sum(1 for i in ids if not is_replica(i)), "replica": sum(1 for i in ids if is_replica(i))}
    by_kind: dict[str, dict] = {}
    for kind, target in al:
        d = by_kind.setdefault(kind, {"real": 0, "replica": 0})
        d["replica" if is_replica(target) else "real"] += 1
    return {"equipment_event": count([r[0] for r in eq]), "alert": by_kind}


def count(args) -> int:
    with args.comm.open(encoding="utf-8") as f:
        rows = list(csv.DictReader(f))
    active = None
    if args.devices:
        with args.devices.open(encoding="utf-8", newline="") as f:
            active = {r["device_id"] for r in csv.DictReader(f)}
    a, b = args.t_from, args.t_to
    tables = db_msg_ids(args)
    stored_all = set().union(*tables.values())
    result = {
        "counted_at": time.time(),
        "window": [a, b],
        "false_comm_lost": comm_entries(rows, a + args.grace, b, active),
        "after_stop_bundle": comm_entries(rows, b, b + args.after, None),
        "history_check": db_history(args, a + args.grace, b),
        "dup_in_table": db_dup_in_table(args),
    }
    if args.recorder:
        ids, redelivered, errors = read_recorder(args.recorder, a, b)
        rec = reconcile(ids, stored_all)
        result["real_events"] = {"received": rec["sent"], "stored": rec["stored_of_sent"],
                                 "missing": len(rec["missing"]), "missing_examples": rec["missing"][:10],
                                 "redelivered_by_broker": redelivered, "bad_payload": errors,
                                 "dup_across_tables": duplicates_across(set(ids), tables)}
    if args.sent_dir:
        ok, failed = read_sent(args.sent_dir)
        rec = reconcile(ok, tables["equip_event_message"])
        result["replica_events"] = {"sent": rec["sent"], "stored": rec["stored_of_sent"],
                                    "missing": len(rec["missing"]), "missing_examples": rec["missing"][:10],
                                    "not_accepted_by_client": failed,
                                    "dup_across_tables": duplicates_across(set(ok), tables)}
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="거짓 통신 끊김, 사건 유실·중복 집계 (SELECT만)")
    ap.add_argument("--container", default="lt-db")
    ap.add_argument("--db", default="team3")
    ap.add_argument("--user", default="team3")
    sub = ap.add_subparsers(dest="cmd", required=True)
    w = sub.add_parser("watch")
    w.add_argument("--out", type=Path, required=True)
    w.add_argument("--seconds", type=float, required=True)
    c = sub.add_parser("count")
    c.add_argument("--comm", type=Path, required=True)
    c.add_argument("--from", dest="t_from", type=float, required=True)
    c.add_argument("--to", dest="t_to", type=float, required=True)
    c.add_argument("--devices", type=Path)
    c.add_argument("--sent-dir", type=Path)
    c.add_argument("--recorder", type=Path)
    c.add_argument("--grace", type=float, default=10.0, help="단계 시작 뒤 거짓 끊김을 세지 않는 초(계획 §4)")
    c.add_argument("--after", type=float, default=90.0, help="단계 뒤 묶음을 볼 초")
    args = ap.parse_args(argv)
    return watch(args) if args.cmd == "watch" else count(args)


if __name__ == "__main__":
    sys.exit(main())
