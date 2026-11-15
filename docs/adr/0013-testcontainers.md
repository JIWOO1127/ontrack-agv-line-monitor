# ADR-0013: DB 테스트: Testcontainers

- 날짜: 2026-11-16
- 상태: 채택 (2026-11-16, T3-8 decision D-006)
- 결정한 사람: 팀 (초안 AI 정리, 팀 검토 필요)

## 배경
ON CONFLICT, timestamptz 같은 PostgreSQL 동작을 테스트에서 확인해야 한다.

## 선택지
1. Testcontainers(실제 PostgreSQL)
2. H2 등 가짜 DB

## 결정
저장 경로를 만들 때 바로 Testcontainers로 테스트한다.

## 결과
감수하는 점: 테스트에 Docker가 필요하고 시간이 조금 늘어난다.
