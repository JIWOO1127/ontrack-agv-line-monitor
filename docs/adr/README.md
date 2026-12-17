# ADR 목록

기술 결정 기록. 새 결정은 `0000-template.md`를 복사해 다음 번호로 만든다.
선택 기준: 팀이 유지보수할 수 있는가, 프로젝트 성격에 맞는가, 2년 후에도 유효한가.

| 번호 | 주제 | 상태 |
| --- | --- | --- |
| 0001 | 뼈대 기술 스택과 실행 방식 (PR #3) | 제안 |
| [0002](0002-data-access.md) | 데이터 접근: JDBC vs JPA vs MyBatis | 채택 |
| [0003](0003-auth-session.md) | 인증: 세션 vs JWT | 채택 |
| [0004](0004-database.md) | DB: MySQL vs PostgreSQL | 채택 |
| [0005](0005-frontend.md) | 프론트엔드: Vue vs React vs 상용 Web SCADA | 채택 |
| [0006](0006-backend.md) | 백엔드: Spring Boot | 채택 |
| [0007](0007-flyway.md) | 스키마 관리: Flyway | 채택 |
| [0008](0008-realtime-websocket.md) | 실시간 화면: WebSocket vs SSE | 채택 |
| [0009](0009-deploy-ci.md) | 배포·CI: Docker, Compose, GitHub Actions | 채택 |
| [0010](0010-collab-tools.md) | 협업 도구: Jira, Confluence, GitHub | 채택 |
| [0011](0011-ai-usage.md) | AI 사용 규칙 | 채택 |
| [0012](0012-mes-if-table.md) | MES 연동: I/F 테이블 | 제안 |
| [0013](0013-testcontainers.md) | DB 테스트: Testcontainers | 채택 |
| [0014](0014-observability.md) | 관측: Actuator + Prometheus + Grafana | 제안 |
| [0015](0015-toxiproxy.md) | 장애 시험: Toxiproxy | 제안 |
| [0016](0016-k6.md) | 부하 시험: k6 | 제안 |
| [0017](0017-field-interface.md) | 현장 인터페이스: RS-485 vs 이더넷 | 채택 |
| [0018](0018-messaging-protocol.md) | 메시지 프로토콜: MQTT vs OPC UA vs Kafka | 채택 (0022가 보완) |
| [0019](0019-vda5050.md) | AGV 데이터 표준: VDA 5050 | 채택 |
| [0020](0020-data-flow-fanout.md) | 수집 데이터 경로: 일직선 vs 세 갈래 | 채택 |
| [0021](0021-current-state-store.md) | 현재 상태 저장소: 서버 메모리 vs Redis | 채택 (측정으로 확정) |
| [0022](0022-server-messaging.md) | 서버단 메시징: MQTT vs Kafka | 채택 (목표 Kafka, 시연 MQTT) |
| [0023](0023-one-way-loop-traffic.md) | AGV 통로: 단방향 순환로 + 교차로 정지 금지 | 채택 |
| [0025](0025-db-socket-timeout.md) | DB 응답 제한: 드라이버 socketTimeout 5초 | 채택 |
