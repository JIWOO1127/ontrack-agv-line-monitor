# ADR-0008: 실시간 화면: WebSocket vs SSE

- 날짜: 2026-11-16
- 상태: 채택
- 결정한 사람: 팀 (초안 AI 정리, 팀 검토 필요)

## 배경
설비·AGV·task·경보를 화면에 실시간으로 보여 줘야 한다.

## 선택지
1. WebSocket(STOMP), 채널별 구독
2. SSE: 서버→브라우저 단방향, 자동 재연결, 더 단순

## 결정
WebSocket(STOMP). 사용자 명령은 REST로 보낸다. (docs/design/interface.md)

## 결과
감수하는 점: 우리 실시간 데이터는 사실상 단방향이라 SSE로도 충분하다는 점은 인정한다. 다시 볼 조건: 프록시·방화벽에서 WebSocket이 막히면 SSE로 바꾼다.
