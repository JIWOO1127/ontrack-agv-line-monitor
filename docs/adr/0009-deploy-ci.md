# ADR-0009: 배포·CI: Docker, Compose, GitHub Actions

- 날짜: 2026-11-16
- 상태: 채택
- 결정한 사람: 팀 (초안 AI 정리, 팀 검토 필요)

## 배경
노트북 5대에 같은 환경을 띄우고, PR마다 자동으로 검사해야 한다.

## 선택지
1. Docker + Compose(profile) + GitHub Actions
2. 각자 로컬 설치

## 결정
개발은 DB만 Docker, 시연은 --profile app으로 전부 컨테이너. 노트북마다 compose 파일 1개. PR과 main push에서 테스트·빌드 자동 실행.

## 결과
좋아지는 점: 누구 PC에서든 같은 환경, 통합 문제를 일찍 발견, "CI 통과 후 머지"(AGENTS.md §12).
