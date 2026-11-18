package com.sfaas3.team3.masterdata.repository;

import com.sfaas3.team3.masterdata.domain.MasterDataChange;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSource;
import com.sfaas3.team3.masterdata.domain.MasterDataVersion;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 메모리에 둔 버전 있는 기준정보. 조회(MasterDataReader)도 이것으로 하므로 반영하면 조회·내보내기에 바로 보인다.
 * 파일 해시(fileSha256)는 보관하지 않는다.
 * load-to-db=false(기본)일 때 MasterDataConfig가 만든다. 재시작하면 시작 JSON(버전 1)으로 돌아간다.
 *
 * <p>스레드: 버전과 데이터를 불변 객체 하나(MasterDataVersion)로 묶어 volatile 참조로 바꾼다.
 * 읽는 쪽은 잠그지 않고 한 시점의 묶음을 본다. 비교·교체는 synchronized로 한 번에 하나만 한다.
 */
public class InMemoryMasterDataVersionStore implements MasterDataVersionStore, MasterDataReader {

    private volatile MasterDataVersion current;

    /** @param initial 시작 검사를 통과한 기준정보(버전 1). null이면 적재하지 않은 상태(버전 0) */
    public InMemoryMasterDataVersionStore(MasterDataSet initial, Instant startedAt) {
        this.current = initial == null
                ? MasterDataVersion.empty(startedAt)
                : new MasterDataVersion(1, startedAt, MasterDataSource.FILE, null, initial);
    }

    @Override
    public MasterDataVersion current() {
        return current;
    }

    /** 버전 비교·같은 내용 판정·교체를 한 잠금 안에서 한다. 읽기(current, findRows)는 잠그지 않는다 */
    @Override
    public synchronized Applied apply(MasterDataChange change) {
        MasterDataVersion now = current;
        if (now.version() != change.expectedVersion()) {
            throw new MasterDataVersionConflictException(change.expectedVersion(), now.version());
        }
        if (change.data().sameRowsAs(now.data())) {
            return new Applied(now, false);
        }
        MasterDataVersion next = new MasterDataVersion(now.version() + 1, change.appliedAt(), change.source(),
                change.appliedBy(), change.data());
        current = next;
        return new Applied(next, true);
    }

    @Override
    public List<Map<String, Object>> findRows(String file) {
        return MasterDataReader.of(current.data()).findRows(file);
    }

    /** 지금 버전 하나에 고정한 읽기. 그 사이 반영이 있어도 바뀌지 않는다 */
    @Override
    public MasterDataReader snapshot() {
        return MasterDataReader.of(current.data());
    }
}
