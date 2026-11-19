package com.sfaas3.team3.masterdata.domain;

import java.util.List;
import java.util.Map;

/**
 * 빈 기준정보로 시작했을 때(T3-24 빈 공장 시작) 쓰는 운영 기준 값. 기본값은 이 클래스 한곳에만 둔다.
 *
 * <p>규칙(11/18 서지우 확인, master-data-admin.md "빈 상태"):
 * <ul>
 *   <li>운영 기준 시트에 행이 <b>하나도 없을 때만</b> 이 행들을 쓴다. 시트가 있는데 행이 빠지면 지금처럼 오류다.</li>
 *   <li>값 = 저장소 docs/design/master-data/settings.json의 11/18 값. 새 숫자를 만들지 않았다.</li>
 *   <li>"숫자는 시트에서만 읽는다"(decision D-057)의 예외다. 업로드·적용하면 시트 값으로 바뀐다(M8·M9 재적재).</li>
 *   <li>검사 라인 대기 정지 기준·재가동 여유는 시트도 "결정 필요"라 넣지 않는다(M9가 null로 읽는다).</li>
 * </ul>
 * 행 모양은 운영 기준 시트와 같다(item, value, unit). 그래서 M8·M9는 시트를 읽는 코드 그대로 이 행을 읽는다.
 */
public final class EmptyMasterDataDefaults {

    public static final List<Map<String, Object>> SETTINGS_ROWS = List.of(
            row("통신 끊김 판정 시간", 5, "초"),   // M8, M9
            row("정격 택트", 124, "초"),           // M9 이하 같음
            row("BF 버퍼 칸 수", 2, "칸"),
            row("정지 권고 주의 기준", 124, "초 (여유 < 1택트)"),
            row("정지 권고 기준", 0, "초 (여유 < 0)"),
            row("정지 권고 해제 기준", 154, "초 (1택트 + 30초)"),
            row("정지 권고 판정 주기", 1, "초"),
            row("충전 진입 기준", 20, "%"));

    private EmptyMasterDataDefaults() {
    }

    /** 운영 기준 시트 행. 행이 하나도 없으면 기본값 행 */
    public static List<Map<String, Object>> settingsOr(List<Map<String, Object>> settingsRows) {
        return settingsRows.isEmpty() ? SETTINGS_ROWS : settingsRows;
    }

    private static Map<String, Object> row(String item, Number value, String unit) {
        return Map.of("item", item, "value", value, "unit", unit);
    }
}
