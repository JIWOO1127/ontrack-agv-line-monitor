package com.sfaas3.team3.masterdata.repository;

/** If-Match로 받은 버전이 지금 버전과 다르다(그 사이 다른 반영이 있었다). 409 CONFLICT */
public class MasterDataVersionConflictException extends RuntimeException {

    private final long expectedVersion;
    private final long currentVersion;

    public MasterDataVersionConflictException(long expectedVersion, long currentVersion) {
        super("기준정보가 그 사이 바뀌었습니다(요청 버전 " + expectedVersion + ", 지금 버전 " + currentVersion
                + "). 다시 검증한 뒤 적용하세요.");
        this.expectedVersion = expectedVersion;
        this.currentVersion = currentVersion;
    }

    public long expectedVersion() {
        return expectedVersion;
    }

    public long currentVersion() {
        return currentVersion;
    }
}
