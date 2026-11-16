package com.sfaas3.team3.fms.cell.domain;

import com.sfaas3.team3.fms.masterdata.domain.MasterData.SpecRule;
import java.util.Optional;
import java.util.function.Function;

/**
 * 사양 → 목적 셀(S13). 순수 Java.
 *
 * <p>규칙(T3-10 §3, §6.2): 기본 셀(default_cell)이 쓸 수 있으면 기본 셀. 차가 있으면 overflow_cell(S4),
 * 고장이면 다른 셀. 둘 다 쓸 수 없으면 선택 없음(대기). <b>가정:</b> 후보는 default → overflow 두 곳뿐이다
 * (그 밖의 셀로는 보내지 않는다).
 */
public final class CellSelector {

    /** @param occupied 차가 있거나 다른 task 가 이미 목적지로 잡은 셀 */
    public record CellStatus(String cellId, boolean faulted, boolean occupied) {
        public boolean usable() {
            return !faulted && !occupied;
        }
    }

    public enum Reason { DEFAULT, OVERFLOW_OCCUPIED, OVERFLOW_FAULT }

    public record CellChoice(String cellId, Reason reason) {}

    public Optional<CellChoice> choose(SpecRule rule, Function<String, CellStatus> statusOf) {
        if (rule.defaultCell() == null || rule.defaultCell().isBlank()) {
            return Optional.empty(); // 셀 단계가 없는 사양(CHASSIS)
        }
        CellStatus def = statusOf.apply(rule.defaultCell());
        if (def.usable()) {
            return Optional.of(new CellChoice(rule.defaultCell(), Reason.DEFAULT));
        }
        String overflow = rule.overflowCell();
        if (overflow == null || overflow.isBlank() || overflow.equals(rule.defaultCell())) {
            return Optional.empty();
        }
        if (statusOf.apply(overflow).usable()) {
            return Optional.of(new CellChoice(overflow, def.faulted() ? Reason.OVERFLOW_FAULT : Reason.OVERFLOW_OCCUPIED));
        }
        return Optional.empty();
    }
}
