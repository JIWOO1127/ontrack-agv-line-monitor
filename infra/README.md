# infra

개발·시연용 인프라 설정을 둔다. 지금은 MQTT 브로커 설정 하나뿐이다.

```
infra/
  mosquitto/mosquitto.conf   MQTT 브로커(Mosquitto 2.0) 설정
```

## MQTT 브로커

`compose.yml`의 `mqtt` 서비스(`eclipse-mosquitto:2.0.22`)가 이 파일을 읽기 전용으로 붙여 쓴다.

```bash
docker compose up -d mqtt                                          # 브로커만 띄우기 (localhost:1883)
docker compose logs mqtt                                           # 브로커 로그
docker compose exec mqtt mosquitto_sub -t "ontrack/#" -t "uagv/#" -v   # 오가는 메시지 보기
```

| 설정 | 값 | 이유 |
| --- | --- | --- |
| `listener` | 1883 | 2.0부터는 적지 않으면 같은 PC에서만 접속된다. 노트북 여러 대가 붙어야 한다 |
| `allow_anonymous` | true | 인터페이스 계약 1장 "인증 없이 시작한다". 인증을 붙일지는 계약의 미정 사항이다 |
| `max_queued_messages` | 50000 | 영속 세션 클라이언트가 끊긴 동안 쌓아 두는 QoS 1·2 메시지 수 상한. 기본값 1000은 백엔드가 약 35초만 꺼져도 차서, 재시작 직후 FMS 재전송까지 버려졌다(측정: [T3-73](../docs/measure/T3-73-resync.md)) |

- `persistence`는 설정하지 않았다(기본값 꺼짐). **브로커가 재시작되면 쌓여 있던 메시지는 사라진다.** 이 경우 FMS 배차 기록은 Redis 보관분(T3-73)에서 다시 받는다. 브로커 재시작 시나리오는 아직 시험하지 않았다.
- 메시지 형식·토픽·QoS는 [interface.md](../docs/design/interface.md)를 따른다.

## 바꿀 때

- 이 폴더와 `compose.yml`은 인프라 파일이다. 사람이 리뷰한 PR로만 바꾼다([AGENTS.md](../AGENTS.md) §10).
- 이미지 태그는 고정한다(`latest` 금지, AGENTS.md §2).
- 값을 바꾸면 위 표의 "이유"와 근거(측정 문서, ADR)를 함께 고친다.
