# ADR-0004: DB: MySQL vs PostgreSQL

- 날짜: 2026-11-16
- 상태: 채택
- 결정한 사람: 팀 (초안 AI 정리, 팀 검토 필요)

## 배경
시간대가 있는 시간 값, 중복 저장 방지, 설비마다 다른 값을 저장해야 한다.

## 선택지
1. PostgreSQL 17
2. MySQL

## 결정
PostgreSQL 17(postgres:17 이미지 고정). timestamptz, ON CONFLICT, JSONB를 쓴다. 수업에서 사용했다.

## 결과
감수하는 점: 일부 팀원은 MySQL이 더 익숙하다. 다시 볼 조건: 이력이 크게 늘면 시계열 확장(TimescaleDB 등) 검토.
