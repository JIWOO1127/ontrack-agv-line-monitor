package com.sfaas3.team3.masterdata.repository;

import com.sfaas3.team3.masterdata.domain.MasterDataChange;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import com.sfaas3.team3.masterdata.domain.MasterDataSource;
import com.sfaas3.team3.masterdata.domain.MasterDataVersion;
import com.sfaas3.team3.masterdata.domain.SheetData;
import com.sfaas3.team3.masterdata.domain.SheetSpec;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * master_data_version 표(변경안 docs/design/master-data-version-schema.sql, 사람 리뷰 전)에 기준정보 버전을 저장하고
 * 최신 버전을 읽는다. load-to-db=true일 때 조회·반영이 모두 이것 하나를 쓴다. master_data_row는 읽지도 쓰지도 않는다.
 *
 * <p>버전 하나 = 16개 시트 스냅샷 한 행(jsonb). 시트마다 {"sheet","columns","rows"}를 넣고, 읽을 때 columns 순서로
 * 행의 열 순서를 되살린다(jsonb는 객체 키 순서를 보존하지 않는다).
 *
 * <p>저장된 버전은 바꾸지 않으므로 마지막으로 읽은 스냅샷 하나를 (version, applied_at)으로 캐시한다. 매 조회는 최신 버전의
 * 머리(version, applied_at)만 읽고, 바뀌었을 때만 jsonb를 다시 읽는다. 서버가 여러 대여도 다른 서버의 반영을 다음 조회에서 본다.
 *
 * <p>SQL은 파라미터 바인딩만 쓴다(AGENTS.md §6). 트랜잭션은 MasterDataImportService가 연다.
 */
public class JdbcMasterDataVersionStore implements MasterDataVersionStore, MasterDataReader {

    private static final String LATEST =
            "SELECT version, applied_at, applied_by, source FROM master_data_version ORDER BY version DESC LIMIT 1";
    private static final String DATA = "SELECT data::text FROM master_data_version WHERE version = ?";
    private static final String COUNT = "SELECT count(*) FROM master_data_version";

    /** 표가 비었을 때만 FILE 버전 1. 서버 두 대가 같이 시작해도 하나만 들어간다 */
    private static final String INSERT_INITIAL = """
            INSERT INTO master_data_version (version, applied_at, applied_by, source, file_sha256, data)
            VALUES (1, CAST(? AS timestamptz), NULL, 'FILE', NULL, CAST(? AS jsonb))
            ON CONFLICT (version) DO NOTHING
            """;

    /**
     * 지금 최신 버전이 정확히 ?일 때만 ? + 1을 넣는다. 미래 버전·옛 버전이면 0행.
     * apply는 LOCK_WRITERS 아래에서 부르므로 보통 1행이다. 조건과 ON CONFLICT는 잠금을 거치지 않은 쓰기에 대한 안전망이다.
     * INSERT ... SELECT의 파라미터는 형을 추론하지 못하므로 CAST를 붙인다.
     */
    private static final String INSERT_NEXT = """
            INSERT INTO master_data_version (version, applied_at, applied_by, source, file_sha256, data)
            SELECT CAST(? AS bigint) + 1, CAST(? AS timestamptz), CAST(? AS bigint), CAST(? AS varchar),
                   CAST(? AS char(64)), CAST(? AS jsonb)
             WHERE COALESCE((SELECT max(version) FROM master_data_version), 0) = CAST(? AS bigint)
            ON CONFLICT (version) DO NOTHING
            """;

    /** 행 편집 버전의 행위·대상. 버전 INSERT와 같은 서비스 트랜잭션에서만 쓴다. */
    private static final String INSERT_ROW_AUDIT = """
            INSERT INTO master_data_audit_detail (version, action, sheet, row_key)
            VALUES (?, ?, ?, ?)
            """;

    /**
     * 반영끼리 줄 세우기. SHARE ROW EXCLUSIVE는 자기 자신·INSERT와 충돌하고 SELECT(ACCESS SHARE)와는 충돌하지 않는다.
     * 그래서 반영하는 동안에도 조회는 막히지 않는다.
     */
    private static final String LOCK_WRITERS = "LOCK TABLE master_data_version IN SHARE ROW EXCLUSIVE MODE";

    private final JdbcTemplate jdbc;
    private final JsonMapper mapper = JsonMapper.builder().build();
    private volatile MasterDataVersion cached;

    public JdbcMasterDataVersionStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean isEmpty() {
        Integer n = jdbc.queryForObject(COUNT, Integer.class);
        return n == null || n == 0;
    }

    /** 표가 비었으면 data를 FILE 버전 1로 넣는다. 이미 있으면 아무것도 하지 않는다. @return 지금 최신 버전 */
    public MasterDataVersion initialize(MasterDataSet data, Instant appliedAt) {
        jdbc.update(INSERT_INITIAL, utc(appliedAt), toJson(data));
        return current();
    }

    @Override
    public MasterDataVersion current() {
        List<Head> heads = jdbc.query(LATEST, (rs, i) -> new Head(rs.getLong("version"),
                rs.getObject("applied_at", OffsetDateTime.class).toInstant(),
                rs.getObject("applied_by", Long.class),
                MasterDataSource.valueOf(rs.getString("source"))));
        if (heads.isEmpty()) {
            return MasterDataVersion.empty(Instant.EPOCH);
        }
        Head head = heads.getFirst();
        MasterDataVersion hit = cached;
        if (hit != null && hit.version() == head.version() && hit.appliedAt().equals(head.appliedAt())) {
            return hit;
        }
        String json = jdbc.queryForObject(DATA, String.class, head.version());
        MasterDataVersion loaded = new MasterDataVersion(head.version(), head.appliedAt(), head.source(),
                head.appliedBy(), fromJson(json));
        cached = loaded;
        return loaded;
    }

    /**
     * 표 잠금(쓰기끼리만 막음) → 최신 버전을 새로 읽음 → 비교·같은 내용 판정 → 필요하면 INSERT. 잠금은 트랜잭션이 끝날 때 풀린다.
     *
     * <p>잠금 뒤에 읽어야 하는 이유: READ COMMITTED에서 문장마다 새 스냅샷을 보므로, 앞 트랜잭션이 커밋한 버전을 잠금을 얻은 뒤의
     * SELECT가 본다. 잠금 없이 읽고 판정하면 그 사이 커밋된 새 버전을 못 보고 changed=false를 줄 수 있다.
     * LOCK TABLE은 트랜잭션 밖에서 부르면 PostgreSQL이 오류를 낸다(트랜잭션 누락을 바로 알 수 있다).
     */
    @Override
    public Applied apply(MasterDataChange change) {
        jdbc.execute(LOCK_WRITERS);
        MasterDataVersion now = current();
        long expected = change.expectedVersion();
        if (now.version() != expected) {
            throw new MasterDataVersionConflictException(expected, now.version());
        }
        if (change.data().sameRowsAs(now.data())) {
            return new Applied(now, false);
        }
        Instant stored = change.appliedAt().truncatedTo(ChronoUnit.MICROS); // timestamptz 정밀도. 응답과 DB 값을 같게
        int inserted = jdbc.update(INSERT_NEXT, expected, utc(stored), change.appliedBy(), change.source().name(),
                change.fileSha256(), toJson(change.data()), expected);
        if (inserted == 0) { // 잠금 아래라 오지 않아야 한다. 표를 직접 고친 경우 등을 위해 남긴다
            Long latest = jdbc.queryForObject("SELECT COALESCE(max(version), 0) FROM master_data_version", Long.class);
            throw new MasterDataVersionConflictException(expected, latest == null ? 0 : latest);
        }
        MasterDataChange.RowAudit audit = change.rowAudit();
        if (audit != null) {
            jdbc.update(INSERT_ROW_AUDIT, expected + 1, audit.action(), audit.sheet(), audit.rowKey());
        }
        // 캐시하지 않는다: 아직 커밋 전이다. 커밋 뒤 다음 current()가 읽는다
        return new Applied(new MasterDataVersion(expected + 1, stored, change.source(), change.appliedBy(),
                change.data()), true);
    }

    @Override
    public List<Map<String, Object>> findRows(String file) {
        return MasterDataReader.of(current().data()).findRows(file);
    }

    @Override
    public MasterDataReader snapshot() {
        return MasterDataReader.of(current().data());
    }

    private record Head(long version, Instant appliedAt, Long appliedBy, MasterDataSource source) {
    }

    private static OffsetDateTime utc(Instant at) {
        return at.atOffset(ZoneOffset.UTC);
    }

    /** {"zones.json": {"sheet":"구역","columns":[...],"rows":[...]}, ...} 시트 순서대로 */
    String toJson(MasterDataSet data) {
        Map<String, Object> root = new LinkedHashMap<>();
        for (SheetSpec spec : MasterDataSheets.ALL) {
            if (data.has(spec.file())) {
                SheetData sheet = data.sheet(spec.file());
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("sheet", sheet.sheet());
                body.put("columns", sheet.columns());
                body.put("rows", sheet.rows());
                root.put(spec.file(), body);
            }
        }
        return mapper.writeValueAsString(root);
    }

    /** 숫자는 JSON 그대로(정수 Integer/Long, 소수 Double). 기준정보 JSON 파일을 읽을 때와 같은 자료형이다 */
    @SuppressWarnings("unchecked")
    MasterDataSet fromJson(String json) {
        Map<String, Object> root = mapper.readValue(json, LinkedHashMap.class);
        Map<String, SheetData> sheets = new LinkedHashMap<>();
        for (SheetSpec spec : MasterDataSheets.ALL) {
            if (!(root.get(spec.file()) instanceof Map<?, ?> body)) {
                continue;
            }
            List<String> columns = (List<String>) body.get("columns");
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Map<String, Object> raw : (List<Map<String, Object>>) body.get("rows")) {
                Map<String, Object> row = new LinkedHashMap<>();
                columns.forEach(c -> row.put(c, raw.get(c)));
                raw.forEach(row::putIfAbsent); // columns에 없는 키(있으면 안 되지만 잃지 않는다)
                rows.add(Collections.unmodifiableMap(row));
            }
            sheets.put(spec.file(), new SheetData(spec.file(), (String) body.get("sheet"), columns, rows));
        }
        return new MasterDataSet(sheets);
    }
}
