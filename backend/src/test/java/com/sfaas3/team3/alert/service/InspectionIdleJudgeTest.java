package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.support.AlertFixtures;
import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

/** 검사 라인 대기 권고는 1차에 자리만 (decision D-060) */
class InspectionIdleJudgeTest {

    @Test
    void 기준값이_결정_필요면_다음_차가_한참_뒤여도_권고하지_않는다() {
        InspectionIdleJudge judge = new InspectionIdleJudge(AlertFixtures.settings(), // 검사 라인 기준값 null
                now -> OptionalDouble.of(9999), "Q-CV1");

        assertThat(judge.judge(null, T0)).isEmpty();
    }
}
