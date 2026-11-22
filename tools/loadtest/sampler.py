"""DB 샘플러 (T3-XXX). 부하 DB 컨테이너 안의 psql을 한 번 띄워 두고, 1초마다 상태 표와 커밋 수를 읽는다.

- samples.csv: `kind,id,ts_epoch,received_epoch` (직전 window초 안에 갱신된 행. 겹친 줄은 analyze.py가 하나로)
- stats.csv:   `epoch,xact_commit` (pg_stat_database. 통계는 서버가 늦게 모아 몇 초 늦을 수 있다, 긴 구간으로 본다)
샘플 1회 = 쿼리 2개 = 커밋 2개(analyze.py --sampler-commits 2로 뺀다). Python DB 라이브러리를 새로 넣지 않으려고
`docker exec -i <container> psql`을 쓴다. 컨테이너 안 로컬 접속이라 비밀번호를 넘기지 않는다(postgres 이미지 기본값).

  python tools/loadtest/sampler.py --container lt-db --db team3 --user team3 --out <결과 폴더> --seconds 660
"""

from __future__ import annotations

import argparse
import subprocess
import sys
import time
from pathlib import Path

STATS_MARK = "__STATS__"
END_MARK = "__END__"


def sample_sql(window_s: float) -> str:
    if window_s <= 0:
        raise ValueError(f"window는 0보다 커야 한다: {window_s}")
    w = f"interval '{float(window_s)} seconds'"   # 숫자로 검사한 값만 넣는다(외부 입력 아님)
    return (
        "SELECT 'e', equip_id, extract(epoch FROM last_ts), extract(epoch FROM last_received_at) "
        f"FROM equipment_state WHERE last_received_at > now() - {w} "
        "UNION ALL SELECT 'l', zone_id, extract(epoch FROM last_ts), extract(epoch FROM last_received_at) "
        f"FROM line_state WHERE last_received_at > now() - {w} "
        "UNION ALL SELECT 'a', agv_id, extract(epoch FROM last_ts), extract(epoch FROM last_received_at) "
        f"FROM agv_state WHERE last_received_at > now() - {w};\n"
        f"\\echo {STATS_MARK}\n"
        "SELECT extract(epoch FROM clock_timestamp()), xact_commit FROM pg_stat_database "
        "WHERE datname = current_database();\n"
        f"\\echo {END_MARK}\n"
    )


def split_block(lines: list[str]) -> tuple[list[str], tuple[float, int] | None]:
    """psql 출력 한 덩어리 → (샘플 줄들, (epoch, xact_commit))."""
    i = lines.index(STATS_MARK)
    samples = [l for l in lines[:i] if l]
    stats = None
    for l in lines[i + 1:]:
        if l:
            epoch, commits = l.split(",")
            stats = (float(epoch), int(commits))
    return samples, stats


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="부하 시험 DB 샘플러")
    ap.add_argument("--container", required=True)
    ap.add_argument("--db", required=True)
    ap.add_argument("--user", required=True)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--seconds", type=float, required=True)
    ap.add_argument("--window", type=float, default=2.0)
    args = ap.parse_args(argv)
    args.out.mkdir(parents=True, exist_ok=True)

    psql = subprocess.Popen(
        ["docker", "exec", "-i", args.container, "psql", "-U", args.user, "-d", args.db,
         "-X", "-q", "-A", "-t", "-F", ",", "-v", "ON_ERROR_STOP=0"],
        stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, encoding="utf-8", bufsize=1)
    query = sample_sql(args.window)
    samples_f = (args.out / "samples.csv").open("a", encoding="utf-8")
    stats_f = (args.out / "stats.csv").open("a", encoding="utf-8")
    if stats_f.tell() == 0:
        stats_f.write("epoch,xact_commit,query_s\n")
    end = time.time() + args.seconds
    tick = time.time()
    slow = 0
    try:
        while tick < end:
            started = time.time()
            psql.stdin.write(query)
            psql.stdin.flush()
            block = []
            while (line := psql.stdout.readline()) != "":
                line = line.rstrip("\n")
                if line == END_MARK:
                    break
                block.append(line)
            else:
                print("psql이 끝났다", file=sys.stderr)
                return 1
            samples, stats = split_block(block)
            took = time.time() - started
            samples_f.writelines(s + "\n" for s in samples)
            if stats:
                stats_f.write(f"{stats[0]:.3f},{stats[1]},{took:.3f}\n")
            samples_f.flush()
            stats_f.flush()
            tick += 1.0
            if took > 1.0:      # 쿼리가 1초를 넘으면 밀린 칸을 건너뛰고 센다
                slow += 1
                tick = max(tick, time.time())
            time.sleep(max(0.0, tick - time.time()))
    except KeyboardInterrupt:
        pass
    finally:
        samples_f.close()
        stats_f.close()
        psql.stdin.close()
        psql.wait(timeout=10)
    print(f"끝. 1초 넘은 샘플 {slow}회", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
