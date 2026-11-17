package com.sfaas3.team3.masterdata.dto;

import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * MQTT ontrack/v1/master-data/changed 본문 (interface.md §3.10, master-data-admin.md 5장 B안):
 * {"msg_id":"…","ts":"2026-11-17T10:15:30.123+09:00","version":13}.
 * 받는 쪽은 version으로 판단하고(같거나 낮으면 무시), 내용은 GET /api/master-data/snapshot으로 가져간다.
 *
 * @param ts 보낸 시각(계약 1장 공통 규칙). 같은 버전을 다시 보내면(재연결 복구) 바뀐다
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record MasterDataChangedMqttMessage(String msgId, String ts, long version) {

    public static MasterDataChangedMqttMessage of(long version, Instant now) {
        return new MasterDataChangedMqttMessage(UUID.randomUUID().toString(), KstTime.format(now), version);
    }
}
