package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.MarginCalc;
import java.util.List;

/** 정지 권고 여유 계산 결과: 계산 값과 원인 후보·조치 제안 */
public record MarginResult(MarginCalc calc, List<AlertNote> causes, List<AlertNote> actions) {

    public MarginResult {
        causes = List.copyOf(causes);
        actions = List.copyOf(actions);
    }
}
