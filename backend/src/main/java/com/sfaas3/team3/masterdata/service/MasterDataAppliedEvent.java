package com.sfaas3.team3.masterdata.service;

import java.time.Instant;

/** 새 기준정보 버전이 적용됐다. 변경 알림(MasterDataChangeNotifier)이 커밋 후에 받는다. */
public record MasterDataAppliedEvent(long version, Instant appliedAt) {
}
