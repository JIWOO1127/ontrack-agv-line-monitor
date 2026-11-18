package com.sfaas3.team3.masterdata.domain;

import java.time.Instant;

/**
 * 지금 쓰고 있는 기준정보와 그 버전.
 *
 * @param version   0 = 아무것도 적재되지 않음, 1 = 처음 적재한 시작 JSON(FILE), 그 뒤 반영마다 1씩
 * @param appliedAt 이 버전이 적용된 시각
 * @param source    출처. version 0이면 null
 * @param appliedBy 반영한 사용자 id(users.id). FILE·version 0이면 null
 * @param data      기준정보. version 0이면 null
 */
public record MasterDataVersion(long version, Instant appliedAt, MasterDataSource source, Long appliedBy,
        MasterDataSet data) {

    public static MasterDataVersion empty(Instant at) {
        return new MasterDataVersion(0, at, null, null, null);
    }
}
