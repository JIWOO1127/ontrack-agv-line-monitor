# ADR-0002: 데이터 접근: JDBC vs JPA vs MyBatis

- 날짜: 2026-11-16
- 상태: 채택
- 결정한 사람: 팀 (초안 AI 정리, 팀 검토 필요)

## 배경
시계열 이력(설비·AGV 상태, 이벤트)을 많이 저장한다. 묶음 insert, ON CONFLICT, timestamptz를 SQL로 직접 다뤄야 한다. 엔티티 관계는 단순하다.

## 선택지
1. Spring JDBC(JdbcTemplate)
2. JPA: 관계가 복잡할 때 생산성이 높지만 대량 insert와 생성 SQL 확인에 학습 비용이 든다
3. MyBatis: SQL을 직접 쓰는 점은 같지만 XML 매핑이 하나 더 생긴다

## 결정
Spring JDBC. 지금 백엔드 코드(JdbcUserRepository)가 이 방식이다.

## 결과
좋아지는 점: SQL을 그대로 보고 리뷰한다. 감수하는 점: 행 매핑 반복 코드, 파라미터 바인딩 규칙(AGENTS.md §6)을 사람이 지켜야 한다. 다시 볼 조건: 사용자·권한·기준정보처럼 관계가 많은 도메인이 커지면 그 부분만 JPA 검토.
