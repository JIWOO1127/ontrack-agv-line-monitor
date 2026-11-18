package com.sfaas3.team3.fms.traffic.domain;

import com.sfaas3.team3.fms.traffic.domain.TrafficMap.LinkSpec;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap.NodeSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 시험용 배치. 기준정보(docs/design/master-data nodes·edges)에서 옮겨 적은 부분 그래프다.
 * <ul>
 *   <li>{@link #bodyChain()}: 차체 AGV 망(main·PR #97 모두 같다). 양방향 단일 선로 + 도킹 스퍼, 통제 구역 없음.</li>
 *   <li>{@link #mainParts()}: 부품 AGV 망, main(74c155a). INT-01 이 N_P2–N_KT–D_KT 한 점 교차로.</li>
 *   <li>{@link #layout97Parts()}: 부품 AGV 망, PR #97(feat/T3-58-layout-confluence 8ed28a3).
 *       INT-01 이 N_KT_W–N_KT–N_KT_E 세 노드 구역.</li>
 * </ul>
 * 노드 ID 는 이 시험 데이터에만 있다. 도메인 코드에는 박지 않는다.
 */
final class TrafficFixtures {
    private TrafficFixtures() {}

    static final String ZONE = "INT-01";

    record Layout(List<NodeSpec> nodes, List<LinkSpec> links) {
        TrafficMap map() {
            return TrafficMap.of(nodes, links, TrafficMap.DEFAULT_MULTI_OCCUPANCY_KINDS);
        }
    }

    private static final class B {
        final List<NodeSpec> nodes = new ArrayList<>();
        final List<LinkSpec> links = new ArrayList<>();
        final String network;

        B(String network) {
            this.network = network;
        }

        B node(String kind, String... ids) {
            for (String id : ids) {
                nodes.add(new NodeSpec(id, kind));
            }
            return this;
        }

        B link(String a, String b) {
            links.add(new LinkSpec(a, b, network, null, true));
            return this;
        }

        B zoned(String a, String b) {
            links.add(new LinkSpec(a, b, network, ZONE, true));
            return this;
        }

        Layout done() {
            return new Layout(List.copyOf(nodes), List.copyOf(links));
        }
    }

    static Layout bodyChain() {
        return new B("차체")
                .node("aisle", "V0", "V_S1", "V_S2", "V_S3", "V_S4", "V_Q1", "V_BF", "V_CB1", "V_CB2")
                .node("dock", "D_S1", "D_S2", "D_S3", "D_S4", "D_BF", "D_Q1")
                .node("charge", "D_CHB1", "D_CHB2")
                .node("park", "D_WB")
                .link("V0", "V_S1").link("V_S1", "V_S2").link("V_S2", "V_S3").link("V_S3", "V_S4")
                .link("V_S4", "V_Q1").link("V_Q1", "V_BF").link("V_BF", "V_CB1").link("V_CB1", "V_CB2")
                .link("V_BF", "D_BF").link("V_Q1", "D_Q1").link("V_CB1", "D_CHB1").link("V_CB2", "D_CHB2")
                .link("V_CB2", "D_WB")
                .link("V_S1", "D_S1").link("V_S2", "D_S2").link("V_S3", "D_S3").link("V_S4", "D_S4")
                .done();
    }

    static Layout mainParts() {
        return new B("부품")
                .node("aisle", "N_W1", "N_WH", "N_P2", "N_KT", "N_CH1", "N_CH2", "N_W2", "P_S1", "P_S2", "P_S3", "P_S4")
                .node("dock", "D_S1S", "D_S2S", "D_S3S", "D_S4S", "D_WH", "D_KT")
                .node("charge", "D_CHA1", "D_CHA2")
                .node("park", "D_P2")
                .link("D_WH", "N_WH").link("N_W1", "N_WH").link("N_WH", "N_P2").link("N_P2", "D_P2")
                .zoned("N_P2", "N_KT").zoned("N_KT", "D_KT")
                .link("N_KT", "N_CH1").link("N_CH1", "D_CHA1").link("N_CH1", "N_CH2").link("N_CH2", "D_CHA2")
                .link("N_W1", "N_W2").link("N_W2", "P_S1").link("P_S1", "P_S2").link("P_S2", "P_S3")
                .link("P_S3", "P_S4")
                .link("P_S1", "D_S1S").link("P_S2", "D_S2S").link("P_S3", "D_S3S").link("P_S4", "D_S4S")
                .done();
    }

    static Layout layout97Parts() {
        return new B("부품")
                .node("aisle", "N_WH", "N_P2", "N_KT", "N_KT_W", "N_KT_E", "N_CH1", "N_CH2",
                        "P_S1", "P_S2", "P_S3", "P_S4")
                .node("dock", "D_S1S", "D_S2S", "D_S3S", "D_S4S", "D_WH", "D_KT")
                .node("charge", "D_CHA1", "D_CHA2")
                .node("park", "D_P2")
                .link("N_P2", "D_P2").link("N_P2", "N_WH").link("N_WH", "D_WH").link("N_WH", "P_S1")
                .link("P_S1", "D_S1S").link("P_S1", "P_S2").link("P_S2", "D_S2S").link("P_S2", "N_KT_W")
                .zoned("N_KT_W", "N_KT").zoned("N_KT", "D_KT").zoned("N_KT", "N_KT_E")
                .link("N_KT_E", "P_S3").link("P_S3", "D_S3S").link("P_S3", "P_S4").link("P_S4", "D_S4S")
                .link("P_S4", "N_CH1").link("N_CH1", "D_CHA1").link("N_CH1", "N_CH2").link("N_CH2", "D_CHA2")
                .done();
    }

    static Set<String> kinds(String... k) {
        return Set.of(k);
    }
}
