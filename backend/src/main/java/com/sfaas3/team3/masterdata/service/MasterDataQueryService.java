package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import com.sfaas3.team3.masterdata.domain.SheetRows;
import com.sfaas3.team3.masterdata.domain.SheetSpec;
import com.sfaas3.team3.masterdata.repository.MasterDataReader;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * 기준정보 공용 조회(M7, C05). REST(MasterDataController)와 M8(MasterDataTrackingProvider)이 이 서비스 하나로 읽는다.
 * 데이터 출처는 MasterDataReader 하나다(시작 설정에 따라 DB 또는 검사를 통과한 JSON, MasterDataConfig).
 * @Transactional을 두지 않는다: 시트 하나 = SELECT 한 번이고, 메모리에서 읽을 때(DB 없는 환경) 트랜잭션이 DB 연결을 잡으면 안 된다.
 */
@Service
public class MasterDataQueryService {

    /**
     * GET /api/master-data/{sheet}로 내보내는 시트(제안, 확정 필요: docs/design/master-data-load.md 9.4 Q1).
     * 계약(interface.md §4)의 예시 stations·nodes·edges·routes + C05 구역·AGV·사양 + C06 공통 코드
     * + 3D 자동 배치의 설비(화면 설계서 3.1). 순서는 응답·문서에 쓰는 순서다.
     */
    public static final List<String> API_SHEETS = List.of(
            "zones", "stations", "nodes", "edges", "routes", "equipment", "agvs", "specs", "codes",
            "routing", "settings");

    private final MasterDataReader reader;

    public MasterDataQueryService(MasterDataReader reader) {
        this.reader = reader;
    }

    /**
     * REST용. 허용 목록에 있는 시트면 행(적재 전이면 빈 목록), 없으면 empty.
     * 시트 키는 대소문자·확장자를 바꾸지 않고 목록과 정확히 같아야 한다.
     */
    public Optional<SheetRows> findApiSheet(String sheet) {
        if (sheet == null || !API_SHEETS.contains(sheet)) {
            return Optional.empty();
        }
        return Optional.of(read(spec(sheet)));
    }

    /**
     * 내부 조회(M8 등). 기준정보 16개 시트 어느 것이든 읽는다. 행은 시트 순서, 적재 전이면 빈 목록.
     *
     * @throws IllegalArgumentException 모르는 시트 키
     */
    public List<Map<String, Object>> rows(String sheet) {
        return read(spec(sheet)).rows();
    }

    /**
     * 16개 시트가 모두 비었는가(빈 공장 시작, T3-24). M8·M9는 이때만 빈 구조로 뜬다. 일부 시트만 비면 false다.
     * 여러 시트를 읽으므로 같은 버전을 보려면 snapshot()에서 부른다.
     */
    public boolean isEmpty() {
        return MasterDataSheets.ALL.stream().allMatch(spec -> reader.findRows(spec.file()).isEmpty());
    }

    /** 지금 버전 하나에 고정한 조회. 여러 시트를 읽는 동안 반영이 있어도 같은 버전을 본다(Excel 내보내기) */
    public MasterDataQueryService snapshot() {
        return new MasterDataQueryService(reader.snapshot());
    }

    private SheetRows read(SheetSpec spec) {
        List<Map<String, Object>> rows = reader.findRows(spec.file()).stream()
                .map(Collections::unmodifiableMap)
                .toList();
        return new SheetRows(sheetKey(spec), spec.sheetName(), rows);
    }

    private static SheetSpec spec(String sheet) {
        return MasterDataSheets.of(sheet + ".json")
                .orElseThrow(() -> new IllegalArgumentException("모르는 기준정보 시트: " + sheet));
    }

    private static String sheetKey(SheetSpec spec) {
        return spec.file().substring(0, spec.file().length() - ".json".length());
    }
}
