package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.masterdata.domain.MasterDataChange;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import com.sfaas3.team3.masterdata.domain.MasterDataSource;
import com.sfaas3.team3.masterdata.domain.MasterDataVersion;
import com.sfaas3.team3.masterdata.domain.RowNumbers;
import com.sfaas3.team3.masterdata.domain.SheetSpec;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionConflictException;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionStore;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

/**
 * 기준정보 행 단위 편집(master-data-admin.md 3.3). 지금은 설비·AGV 행 삭제만 연다.
 * Excel 반영과 같은 길: 지금 버전 전체에서 행 하나를 뺀 후보 → 삭제 보호(4장) → 전체 검사 → 저장소 apply(원자적 버전 비교)
 * → 커밋 뒤 변경 알림. 막히거나 검사에 실패하면 기준정보·버전·알림이 그대로다.
 */
public class MasterDataRowService {

    private static final Logger log = LoggerFactory.getLogger(MasterDataRowService.class);

    /** 행 삭제를 여는 시트 키 */
    static final Set<String> DELETABLE = Set.of("equipment", "agvs");

    private final MasterDataValidator validator;
    private final MasterDataVersionStore store;
    private final MasterDataDeletionGuard guard;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public MasterDataRowService(MasterDataValidator validator, MasterDataVersionStore store,
            MasterDataDeletionGuard guard, ApplicationEventPublisher events, Clock clock) {
        this.validator = validator;
        this.store = store;
        this.guard = guard;
        this.events = events;
        this.clock = clock;
    }

    public record Deleted(long version, Instant appliedAt) {
    }

    /**
     * @param sheetKey        equipment 또는 agvs
     * @param id              키 열 값(equip_id, agv_id)
     * @param expectedVersion If-Match 버전
     * @throws MasterDataVersionConflictException If-Match가 지금 버전과 다름(409)
     * @throws BusinessException                  NOT_FOUND(404): 행 삭제를 열지 않은 시트·없는 행.
     *                                            CONFLICT(409): 참조 중인 설비·작업 중인 AGV
     * @throws MasterDataImportInvalidException   후보가 기준정보 검사에 실패(400)
     */
    @Transactional
    public Deleted delete(String sheetKey, String id, long expectedVersion, long actorId) {
        SheetSpec spec = deletableSheet(sheetKey);
        MasterDataVersion now = store.current();
        if (now.version() != expectedVersion) {
            throw new MasterDataVersionConflictException(expectedVersion, now.version());
        }
        if (now.data() == null || !now.data().has(spec.file())) {
            throw notFound(spec, id);
        }
        List<Map<String, Object>> rows = new ArrayList<>(now.data().rows(spec.file()));
        if (!rows.removeIf(r -> id.equals(spec.keyOf(r)))) {
            throw notFound(spec, id);
        }
        MasterDataSet candidate = now.data().withRows(spec.file(), rows);
        guard.check(now.data(), candidate);
        MasterDataCheck check = validator.check(candidate, List.of(), RowNumbers.SEQUENTIAL);
        if (!check.errors().isEmpty()) {
            throw new MasterDataImportInvalidException(check.errors());
        }
        // 버전 비교·교체는 저장소의 원자적 연산이 다시 한다(위 비교 뒤에 끼어든 반영은 여기서 409)
        MasterDataVersionStore.Applied result = store.apply(new MasterDataChange(expectedVersion, check.data(),
                clock.instant(), MasterDataSource.EDIT, actorId, null,
                new MasterDataChange.RowAudit("MASTER_DATA_ROW_DELETE", spec.key(), id)));
        MasterDataVersion v = result.version();
        log.info("기준정보 행 삭제: {} {} (버전 {} → {}, 사용자 id {})", spec.key(), id, expectedVersion, v.version(),
                actorId);
        if (result.changed()) {
            events.publishEvent(new MasterDataAppliedEvent(v.version(), v.appliedAt()));
        }
        return new Deleted(v.version(), v.appliedAt());
    }

    private static SheetSpec deletableSheet(String sheetKey) {
        if (!DELETABLE.contains(sheetKey)) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "행 삭제를 지원하지 않는 시트입니다: " + sheetKey);
        }
        return MasterDataSheets.of(sheetKey + ".json").orElseThrow();
    }

    private static BusinessException notFound(SheetSpec spec, String id) {
        return new BusinessException(ErrorCode.NOT_FOUND, spec.key() + " 시트에 " + id + " 행이 없습니다.");
    }
}
