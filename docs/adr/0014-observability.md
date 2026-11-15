# ADR-0014: 관측: Actuator + Prometheus + Grafana

- 날짜: 2026-11-16
- 상태: 제안
- 결정한 사람: 팀 (초안 AI 정리, 팀 검토 필요)

## 배경
지연·처리량·오류를 숫자로 봐야 한다(AGENTS.md: 측정한 값만 쓴다).

## 선택지
1. Actuator + Prometheus + Grafana
2. 로그만 보기

## 결정
compose에 obs 프로필로 따로 두고 필요할 때만 띄운다. end-to-end가 돌기 시작하면 도입한다.

## 결과
감수하는 점: 노트북 메모리를 1GB 안팎 더 쓸 것으로 추정(측정 아님).
