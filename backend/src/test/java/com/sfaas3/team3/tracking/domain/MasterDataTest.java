package com.sfaas3.team3.tracking.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.support.TestMasterData;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class MasterDataTest {

    @Test
    public void A3_공정_목록은_섞어서_넣어도_라우팅_seq_순서로_나온다() {
        MasterData basic = TestMasterData.basic();
        List<StepDef> shuffled = new ArrayList<>(basic.steps());
        Collections.shuffle(shuffled, new Random(16));

        MasterData md = new MasterData(basic.equipIds(), basic.zoneIds(), basic.agvIds(), basic.specCodes(),
                basic.kitCodes(), shuffled, basic.commLostAfter());

        assertThat(md.steps()).extracting(StepDef::stepId).containsExactly(
                "IN", "M1", "M2", "M3", "M4", "M5", "BF", "S1", "S2", "S3", "S4", "Q1", "Q2", "Q3", "OUT");
        assertThat(md.steps()).extracting(StepDef::seq).isSorted();
    }

    @Test
    public void A3_공정_ID로_찾을_수_있다() {
        MasterData md = TestMasterData.basic();

        assertThat(md.step("BF")).hasValueSatisfying(bf -> assertThat(bf.hasStart()).isFalse());
        assertThat(md.step("S9")).isEmpty();
    }
}
