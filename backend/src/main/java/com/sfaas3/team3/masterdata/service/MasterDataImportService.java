package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.masterdata.domain.MasterDataChange;
import com.sfaas3.team3.masterdata.domain.MasterDataError;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSource;
import com.sfaas3.team3.masterdata.domain.MasterDataVersion;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionConflictException;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionStore;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

/**
 * 기준정보 Excel 업로드(C04, POST /api/master-data/imports). 검증(dry_run)과 반영이 같은 파서·같은 검사기를 쓴다.
 * 그래서 검증을 통과한 파일은 그 사이 버전이 바뀌지 않았다면 반영도 통과한다.
 *
 * <ul>
 *   <li>검증(preview): 읽기만 한다. 저장·버전 증가·감사 로그·변경 알림이 없다</li>
 *   <li>반영(apply, 한 트랜잭션): 다시 읽고 검사 → 오류면 400(저장소를 부르지 않음) →
 *       저장소 apply 한 번(원자적: 지금 버전 ≠ If-Match면 내용이 같아도 409, 같은 내용이면 changed=false, 아니면 새 버전) →
 *       changed=true일 때만 변경 이벤트. 알림(MasterDataChangeNotifier)은 커밋된 뒤에만 나간다</li>
 * </ul>
 * DB 모드(JdbcMasterDataVersionStore)에서는 저장소 apply가 이 트랜잭션 안에서 표를 잠그고 판정·저장한다. 롤백되면 알림도 없다.
 */
public class MasterDataImportService {

    private static final Logger log = LoggerFactory.getLogger(MasterDataImportService.class);

    /** 파일 하나의 크기 제한 5 MiB. application.yml spring.servlet.multipart.max-file-size와 같다 */
    public static final long MAX_FILE_BYTES = 5_242_880L;

    private final MasterDataWorkbookParser parser;
    private final MasterDataValidator validator;
    private final MasterDataVersionStore store;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final MasterDataDeletionGuard guard;

    /** 삭제 보호에서 AGV 작업 상태를 보지 않는다(설비 참조만 본다). 단위 시험용 */
    public MasterDataImportService(MasterDataWorkbookParser parser, MasterDataValidator validator,
            MasterDataVersionStore store, ApplicationEventPublisher events, Clock clock) {
        this(parser, validator, store, events, clock, new MasterDataDeletionGuard(AgvWorkLookup.NONE));
    }

    public MasterDataImportService(MasterDataWorkbookParser parser, MasterDataValidator validator,
            MasterDataVersionStore store, ApplicationEventPublisher events, Clock clock,
            MasterDataDeletionGuard guard) {
        this.parser = parser;
        this.validator = validator;
        this.store = store;
        this.events = events;
        this.clock = clock;
        this.guard = guard;
    }

    /**
     * @param ok             errors가 비었는가
     * @param data           읽은 시트(구조가 틀린 시트는 빠짐)
     * @param currentVersion 검증한 시점의 버전. 반영할 때 If-Match로 보낸다
     */
    public record Preview(boolean ok, List<MasterDataError> errors, List<MasterDataError> warnings,
            MasterDataSet data, long currentVersion) {
    }

    /** @param changed false면 지금 내용과 같아 새 버전을 만들지 않았다(version·appliedAt은 지금 것) */
    public record Applied(long version, Instant appliedAt, boolean changed) {
    }

    /**
     * 반영하지 않고 검사만 한다.
     *
     * @throws MasterDataWorkbookUnreadableException Excel 통합 문서로 읽을 수 없음
     */
    public Preview preview(byte[] file) {
        long currentVersion = store.current().version();
        Checked checked = check(file);
        return new Preview(checked.errors().isEmpty(), checked.errors(), checked.warnings(), checked.data(),
                currentVersion);
    }

    /**
     * @param expectedVersion If-Match 버전(검증 응답의 current_version)
     * @param actorId         반영한 사용자 id (로그용. 감사 로그 표는 별도 작업)
     * @throws MasterDataWorkbookUnreadableException Excel 통합 문서로 읽을 수 없음
     * @throws MasterDataImportInvalidException      기준정보 규칙 위반. 아무것도 바꾸지 않는다
     * @throws MasterDataVersionConflictException    그 사이 버전이 바뀜. 아무것도 바꾸지 않는다
     * @throws com.sfaas3.team3.common.exception.BusinessException CONFLICT: 후보에서 지운 설비를 아직 참조하거나
     *                                               지운 AGV가 작업 중(MasterDataDeletionGuard). 아무것도 바꾸지 않는다
     */
    @Transactional
    public Applied apply(byte[] file, long expectedVersion, long actorId) {
        Checked checked = check(file);
        // 삭제 보호(4장): 행 삭제 API와 같은 규칙. 지운 설비를 후보가 아직 참조하면 검사기도 400을 내지만,
        // 이유를 알 수 있게 409를 먼저 준다. If-Match가 이미 틀렸으면 아래 저장소 apply가 409를 준다.
        MasterDataVersion now = store.current();
        if (now.version() == expectedVersion) {
            guard.check(now.data(), checked.data());
        }
        if (!checked.errors().isEmpty()) {
            throw new MasterDataImportInvalidException(checked.errors());
        }
        // 버전 비교·같은 내용 판정·교체는 저장소의 원자적 연산 하나다. 여기서 current()로 미리 판정하지 않는다
        // (검증 중이나 판정 직후에 다른 반영이 끼어들면 옛 If-Match에 changed=false를 줄 수 있다).
        MasterDataVersionStore.Applied result = store.apply(new MasterDataChange(expectedVersion, checked.data(),
                clock.instant(), MasterDataSource.IMPORT, actorId, sha256(file)));
        MasterDataVersion v = result.version();
        if (!result.changed()) {
            log.info("기준정보 반영 요청: 지금 버전 {}과 내용이 같아 새 버전을 만들지 않았다 (사용자 id {})", v.version(), actorId);
            return new Applied(v.version(), v.appliedAt(), false);
        }
        log.info("기준정보 반영: 버전 {} → {} (사용자 id {}, Excel 업로드)", expectedVersion, v.version(), actorId);
        events.publishEvent(new MasterDataAppliedEvent(v.version(), v.appliedAt()));
        return new Applied(v.version(), v.appliedAt(), true);
    }

    private static String sha256(byte[] file) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256을 쓸 수 없다", e);
        }
    }

    private record Checked(MasterDataSet data, List<MasterDataError> errors, List<MasterDataError> warnings) {
    }

    private Checked check(byte[] file) {
        MasterDataWorkbookParser.Result read = parser.parse(file);
        MasterDataCheck check = validator.check(read.data(), read.errors(), read.rowNumbers());
        return new Checked(check.data(), check.errors(), read.warnings());
    }
}
