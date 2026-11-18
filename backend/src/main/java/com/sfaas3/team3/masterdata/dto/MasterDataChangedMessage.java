package com.sfaas3.team3.masterdata.dto;

import com.sfaas3.team3.masterdata.service.MasterDataAppliedEvent;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** WebSocket /topic/master-data 메시지: {"version":13,"applied_at":"2026-11-17T10:15:30.123+09:00"} */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record MasterDataChangedMessage(long version, String appliedAt) {

    public static MasterDataChangedMessage from(MasterDataAppliedEvent event) {
        return new MasterDataChangedMessage(event.version(), KstTime.format(event.appliedAt()));
    }
}
