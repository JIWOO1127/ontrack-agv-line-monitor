package com.sfaas3.team3.plan.mqtt;

/**
 * MQTT 발행 실패. 브로커가 받았는지에 따라 둘로 나눈다 (docs/design/plan-release.md §3).
 */
public class PublishException extends RuntimeException {

    public enum Kind {
        /** 보내기 전에 실패(연결 없음, 끊는 중 등). 브로커는 받지 않았다 */
        NOT_SENT,
        /** 보냈지만 시간 안에 PUBACK이 오지 않았다. 브로커가 받았는지 알 수 없다 */
        UNCONFIRMED
    }

    private final Kind kind;

    public PublishException(Kind kind, String message) {
        this(kind, message, null);
    }

    public PublishException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
