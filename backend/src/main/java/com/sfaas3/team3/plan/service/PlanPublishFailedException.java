package com.sfaas3.team3.plan.service;

import com.sfaas3.team3.plan.mqtt.PublishException;

/**
 * MQTT 발행이 확인되지 않아 발행하지 않은 것으로 되돌렸다(상태 VALIDATED, DB 롤백). 다시 발행할 수 있다.
 * 응답 제안: 503 MQTT_UNAVAILABLE (docs/design/plan-release.md §3). kind로 메시지를 나눈다.
 */
public class PlanPublishFailedException extends RuntimeException {

    private final String planId;
    private final PublishException.Kind kind;

    public PlanPublishFailedException(String planId, PublishException.Kind kind, Throwable cause) {
        super(message(kind), cause);
        this.planId = planId;
        this.kind = kind;
    }

    private static String message(PublishException.Kind kind) {
        return kind == PublishException.Kind.NOT_SENT
                ? "MQTT 브로커에 연결되지 않아 발행하지 못했습니다. 잠시 뒤 다시 발행해 주세요."
                : "MQTT 브로커가 수신을 확인하지 않았습니다. 다시 발행해 주세요(같은 메시지로 다시 보내므로 두 번 투입되지 않습니다).";
    }

    public String planId() {
        return planId;
    }

    public PublishException.Kind kind() {
        return kind;
    }
}
