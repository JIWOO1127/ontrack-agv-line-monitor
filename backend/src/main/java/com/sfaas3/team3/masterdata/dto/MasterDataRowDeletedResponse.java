package com.sfaas3.team3.masterdata.dto;

import com.sfaas3.team3.masterdata.service.MasterDataRowService.Deleted;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** DELETE /api/master-data/{sheet}/rows/{id} 성공: {"version":13,"applied_at":"...+09:00"} (master-data-admin.md 3.3) */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record MasterDataRowDeletedResponse(long version, String appliedAt) {

    public static MasterDataRowDeletedResponse from(Deleted deleted) {
        return new MasterDataRowDeletedResponse(deleted.version(), KstTime.format(deleted.appliedAt()));
    }
}
