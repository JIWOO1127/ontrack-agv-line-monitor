package com.sfaas3.team3.fms.charge.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.charge.domain.ChargeManager.ChargeOrder;
import com.sfaas3.team3.fms.charge.domain.ChargeSettings.Charger;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

/** T3-44: 충전 필요 판정, 충전기 점유, 배정 제외, 충전 order 결정(발행은 하지 않는다). */
class ChargeManagerTest {
    static final List<Charger> CHARGERS = List.of(new Charger("ST-CHB-1", "CH-B"), new Charger("ST-CHB-2", "CH-B"),
            new Charger("ST-CHA-1", "CH-A"), new Charger("ST-CHA-2", "CH-A"));
    static final Map<String, String> ZONES = Map.of("AGV-B01", "CH-B", "AGV-B02", "CH-B", "AGV-B03", "CH-B",
            "AGV-P01", "CH-A", "AGV-P02", "CH-A");
    // 시험용 값이다(실제 값은 기준정보에서 온다).
    static final ChargeSettings SETTINGS = new ChargeSettings(20, 80, CHARGERS);

    final ChargeManager m = new ChargeManager(SETTINGS, ZONES);
    final ChargerPool.Distance flat = (agv, c) -> OptionalDouble.of(10);

    /** 쉬는 AGV(task 없음, 멈춤, 충전소 아님). */
    void idle(String agv, Double battery) {
        m.onReport(agv, battery, false, null, false);
    }

    @Test
    void lowBatteryAgvIsExcludedSoOthersStayCandidates() {
        idle("AGV-B01", 15.0);
        idle("AGV-B02", 50.0);
        assertTrue(m.excludedFromAssignment("AGV-B01"));
        assertEquals("BATTERY_LOW", m.exclusionReason("AGV-B01").orElseThrow());
        assertFalse(m.excludedFromAssignment("AGV-B02"));
        assertTrue(m.exclusionReason("AGV-B02").isEmpty());
        assertEquals(ChargeState.NEEDED, m.state("AGV-B01"));
    }

    @Test
    void thirdAgvWaitsWhenBothChargersAreTaken() {
        idle("AGV-B01", 10.0);
        idle("AGV-B02", 12.0);
        idle("AGV-B03", 14.0);
        List<ChargeOrder> orders = m.decide(flat);
        assertEquals(2, orders.size(), "충전기는 두 기뿐");
        assertEquals(ChargeState.MOVING, m.state("AGV-B01"));
        assertEquals(ChargeState.MOVING, m.state("AGV-B02"));
        assertEquals(ChargeState.WAITING, m.state("AGV-B03"), "현재 위치에서 기다린다");
        assertTrue(m.excludedFromAssignment("AGV-B03"));
        assertEquals(2, m.pool().occupied("CH-B"));
        assertTrue(m.decide(flat).isEmpty(), "다시 불러도 새 order 가 없다");
    }

    @Test
    void agvIsACandidateAgainOnceTheReleaseLevelIsReached() {
        idle("AGV-B01", 10.0);
        ChargeOrder o = m.decide(flat).get(0);
        m.onReport("AGV-B01", 10.0, false, o.stationId(), false); // 도착
        assertEquals(ChargeState.CHARGING, m.state("AGV-B01"));
        m.onReport("AGV-B01", 79.9, false, o.stationId(), false);
        assertTrue(m.excludedFromAssignment("AGV-B01"));
        m.onReport("AGV-B01", 80.0, false, o.stationId(), false);
        assertEquals(ChargeState.NONE, m.state("AGV-B01"));
        assertFalse(m.excludedFromAssignment("AGV-B01"));
        assertEquals(0, m.pool().occupied("CH-B"), "충전기 자리를 돌려준다");
    }

    @Test
    void waitingAgvGetsTheFreedCharger() {
        idle("AGV-B01", 10.0);
        idle("AGV-B02", 11.0);
        idle("AGV-B03", 12.0);
        List<ChargeOrder> first = m.decide(flat);
        String station = first.get(0).stationId();
        String agv = first.get(0).agvId();
        m.onReport(agv, 10.0, false, station, false);
        m.onReport(agv, 90.0, false, station, false); // 완료 → 자리 비움
        List<ChargeOrder> next = m.decide(flat);
        assertEquals(1, next.size());
        assertEquals("AGV-B03", next.get(0).agvId());
        assertEquals(station, next.get(0).stationId());
    }

    @Test
    void sameReportTwiceDoesNotTakeASecondSlot() {
        idle("AGV-B01", 10.0);
        idle("AGV-B01", 10.0);
        assertEquals(1, m.decide(flat).size());
        idle("AGV-B01", 10.0);
        assertTrue(m.decide(flat).isEmpty());
        assertEquals(1, m.pool().occupied("CH-B"));
        assertEquals(ChargeState.MOVING, m.state("AGV-B01"));
    }

    @Test
    void unknownBatteryDoesNotChangeTheState() {
        idle("AGV-B01", null);
        assertEquals(ChargeState.NONE, m.state("AGV-B01"));
        idle("AGV-B01", 10.0);
        idle("AGV-B01", null);
        assertEquals(ChargeState.NEEDED, m.state("AGV-B01"), "모르면 그대로");
    }

    @Test
    void batteryOutOfRangeIsIgnored() {
        idle("AGV-B01", -5.0);
        idle("AGV-B01", 100.5);
        idle("AGV-B01", Double.NaN);
        assertEquals(ChargeState.NONE, m.state("AGV-B01"), "음수를 충전 필요로 읽지 않는다");
        idle("AGV-B01", 10.0);
        idle("AGV-B01", 120.0);
        assertEquals(ChargeState.NEEDED, m.state("AGV-B01"), "100 초과를 충전 완료로 읽지 않는다");
    }

    @Test
    void entryLevelIsInclusiveAndReleaseLevelIsInclusive() {
        idle("AGV-B01", 20.01);
        assertEquals(ChargeState.NONE, m.state("AGV-B01"));
        idle("AGV-B01", 20.0);
        assertEquals(ChargeState.NEEDED, m.state("AGV-B01"), "정확히 진입 기준이면 필요");
        idle("AGV-B01", 79.99);
        assertEquals(ChargeState.NEEDED, m.state("AGV-B01"), "사이값은 유지");
        idle("AGV-B01", 80.0);
        assertEquals(ChargeState.NONE, m.state("AGV-B01"), "정확히 완료 기준이면 해제");
    }

    @Test
    void valueBetweenTheLevelsKeepsTheCurrentState() {
        idle("AGV-B01", 50.0);
        assertEquals(ChargeState.NONE, m.state("AGV-B01"));
        idle("AGV-B02", 10.0);
        idle("AGV-B02", 50.0);
        assertEquals(ChargeState.NEEDED, m.state("AGV-B02"));
    }

    @Test
    void bodyAndPartsAgvsUseTheirOwnChargerZone() {
        idle("AGV-B01", 10.0);
        idle("AGV-P01", 10.0);
        List<ChargeOrder> orders = m.decide(flat);
        assertEquals(2, orders.size());
        assertTrue(orders.stream().anyMatch(o -> o.agvId().equals("AGV-B01") && o.stationId().startsWith("ST-CHB-")));
        assertTrue(orders.stream().anyMatch(o -> o.agvId().equals("AGV-P01") && o.stationId().startsWith("ST-CHA-")));
    }

    @Test
    void fullBodyZoneDoesNotPushBodyAgvsIntoThePartsChargers() {
        idle("AGV-B01", 10.0);
        idle("AGV-B02", 10.0);
        idle("AGV-B03", 10.0);
        m.decide(flat);
        assertEquals(0, m.pool().occupied("CH-A"));
        assertEquals(ChargeState.WAITING, m.state("AGV-B03"));
    }

    @Test
    void partsAgvsCanUseBothChargerSlots() {
        idle("AGV-P01", 10.0);
        idle("AGV-P02", 11.0);
        List<ChargeOrder> orders = m.decide(flat);
        assertEquals(List.of("ST-CHA-1", "ST-CHA-2"), orders.stream().map(ChargeOrder::stationId).sorted().toList());
    }

    @Test
    void picksTheNearestFreeChargerAndTiesGoToTheLowerId() {
        idle("AGV-B01", 10.0);
        ChargerPool.Distance near2 = (agv, c) -> OptionalDouble.of(c.stationId().equals("ST-CHB-2") ? 1 : 5);
        assertEquals("ST-CHB-2", m.decide(near2).get(0).stationId());
        ChargeManager other = new ChargeManager(SETTINGS, ZONES);
        other.onReport("AGV-B01", 10.0, false, null, false);
        assertEquals("ST-CHB-1", other.decide(flat).get(0).stationId());
    }

    @Test
    void lowestBatteryAgvGetsTheChargerFirstWhenTheyCompete() {
        ChargeManager one = new ChargeManager(new ChargeSettings(20, 80, List.of(new Charger("ST-CHB-1", "CH-B"))), ZONES);
        one.onReport("AGV-B01", 18.0, false, null, false);
        one.onReport("AGV-B02", 5.0, false, null, false);
        List<ChargeOrder> orders = one.decide(flat);
        assertEquals(1, orders.size());
        assertEquals("AGV-B02", orders.get(0).agvId());
        assertEquals(ChargeState.WAITING, one.state("AGV-B01"));
    }

    @Test
    void agvWithATaskKeepsItButIsExcludedAndGetsNoChargeOrder() {
        m.onReport("AGV-B01", 10.0, true, null, true);
        assertEquals(ChargeState.NEEDED, m.state("AGV-B01"));
        assertTrue(m.excludedFromAssignment("AGV-B01"));
        assertTrue(m.decide(flat).isEmpty(), "task 가 있는 AGV 에는 충전 order 를 내지 않는다");
        assertEquals(0, m.pool().occupied("CH-B"));
        m.onReport("AGV-B01", 9.0, false, null, false); // task 끝남
        assertEquals(1, m.decide(flat).size());
    }

    @Test
    void drivingAgvGetsNoOrderUntilItStops() {
        m.onReport("AGV-B01", 10.0, false, null, true); // 주행 중
        assertTrue(m.decide(flat).isEmpty());
        m.onReport("AGV-B01", 10.0, false, null, false);
        assertEquals(1, m.decide(flat).size());
    }

    @Test
    void movingAndWaitingAreNotReleasedByBatteryAlone() {
        idle("AGV-B01", 10.0);
        idle("AGV-B02", 10.0);
        idle("AGV-B03", 10.0);
        m.decide(flat);
        m.onReport("AGV-B03", 95.0, false, null, false);
        assertEquals(ChargeState.WAITING, m.state("AGV-B03"));
        m.onReport("AGV-B01", 95.0, false, null, false); // 충전소에 닿기 전
        assertEquals(ChargeState.MOVING, m.state("AGV-B01"));
        assertEquals(2, m.pool().occupied("CH-B"));
    }

    @Test
    void arrivalNeedsTheAssignedChargerAndAStop() {
        idle("AGV-B01", 10.0);
        ChargeOrder o = m.decide(flat).get(0);
        String other = o.stationId().equals("ST-CHB-1") ? "ST-CHB-2" : "ST-CHB-1";
        m.onReport("AGV-B01", 10.0, false, other, false);
        assertEquals(ChargeState.MOVING, m.state("AGV-B01"), "다른 충전기 앞은 도착이 아니다");
        m.onReport("AGV-B01", 10.0, false, o.stationId(), true);
        assertEquals(ChargeState.MOVING, m.state("AGV-B01"), "달리는 중이면 아직");
        m.onReport("AGV-B01", 10.0, false, o.stationId(), false);
        assertEquals(ChargeState.CHARGING, m.state("AGV-B01"));
        m.onReport("AGV-B01", 40.0, false, o.stationId(), false);
        assertEquals(ChargeState.CHARGING, m.state("AGV-B01"), "완료 기준 전에는 계속 충전");
    }

    @Test
    void explicitReleaseFreesTheChargerAndClearsTheState() {
        idle("AGV-B01", 10.0);
        m.decide(flat);
        m.release("AGV-B01");
        assertEquals(0, m.pool().occupied("CH-B"));
        assertEquals(ChargeState.NONE, m.state("AGV-B01"));
        m.release("AGV-B01"); // 두 번 불러도 같다
        assertEquals(ChargeState.NONE, m.state("AGV-B01"));
        idle("AGV-B01", 10.0);
        assertEquals(ChargeState.NEEDED, m.state("AGV-B01"), "배터리가 낮으면 다음 보고에서 다시 필요로 본다");
    }

    @Test
    void unknownAgvIsIgnored() {
        assertFalse(m.onReport("AGV-X", 5.0, false, null, false));
        assertFalse(m.excludedFromAssignment("AGV-X"));
        assertEquals(ChargeState.NONE, m.state("AGV-X"));
    }

    @Test
    void zoneWithoutChargersLeavesTheAgvWaiting() {
        ChargeManager none = new ChargeManager(new ChargeSettings(20, 80, List.of()), ZONES);
        none.onReport("AGV-B01", 10.0, false, null, false);
        assertTrue(none.decide(flat).isEmpty());
        assertEquals(ChargeState.WAITING, none.state("AGV-B01"));
    }

    // ---- 충전 order 실패·취소 ----
    @Test
    void failFreesTheChargerAndClearsTheStateUntilTheNextReport() {
        idle("AGV-B01", 10.0);
        m.decide(flat);
        m.fail("AGV-B01");
        assertEquals(ChargeState.NONE, m.state("AGV-B01"));
        assertEquals(0, m.pool().occupied("CH-B"));
        assertFalse(m.excludedFromAssignment("AGV-B01"));
        assertTrue(m.decide(flat).isEmpty(), "다음 보고 전에는 다시 내지 않는다");
        idle("AGV-B01", 10.0);
        assertEquals(ChargeState.NEEDED, m.state("AGV-B01"), "배터리가 낮으면 다음 보고에서 다시 필요");
        assertEquals(1, m.decide(flat).size());
    }

    @Test
    void failKeepsAHealthyBatteryAgvAssignable() {
        idle("AGV-B01", 10.0);
        m.decide(flat);
        m.fail("AGV-B01");
        idle("AGV-B01", 50.0);
        assertEquals(ChargeState.NONE, m.state("AGV-B01"));
        assertFalse(m.excludedFromAssignment("AGV-B01"));
    }

    @Test
    void failDoesNotTouchOtherAgvsChargers() {
        idle("AGV-B01", 10.0);
        idle("AGV-B02", 11.0);
        m.decide(flat);
        m.fail("AGV-B01");
        assertEquals(1, m.pool().occupied("CH-B"));
        assertEquals(ChargeState.MOVING, m.state("AGV-B02"));
        m.fail("AGV-B01"); // 두 번 불러도 같다
        assertEquals(1, m.pool().occupied("CH-B"));
        m.fail("AGV-X"); // 모르는 AGV 는 무시
        assertEquals(ChargeState.MOVING, m.state("AGV-B02"));
    }

    // ---- 실패했지만 실제로는 그 충전기 노드에 서 있는 AGV: 자리를 유지한다 ----
    @Test
    void failWhileStandingOnItsChargerKeepsTheSlot() {
        idle("AGV-B01", 10.0);
        ChargeOrder o = m.decide(flat).get(0);
        m.fail("AGV-B01", o.stationId());
        assertEquals(ChargeState.NONE, m.state("AGV-B01"));
        assertEquals(1, m.pool().occupied("CH-B"), "서 있는 동안은 점유로 둔다");
        assertEquals(o.stationId(), m.pool().chargerOf("AGV-B01").orElseThrow().stationId());
    }

    @Test
    void failElsewhereStillGivesTheSlotBack() {
        idle("AGV-B01", 10.0);
        m.decide(flat);
        m.fail("AGV-B01", "ST-CHA-1"); // 다른 충전기 앞이거나
        assertEquals(0, m.pool().occupied("CH-B"));
        idle("AGV-B02", 10.0);
        m.decide(flat);
        m.fail("AGV-B02", null); // 충전소가 아닌 곳에 서 있다
        assertEquals(0, m.pool().occupied("CH-B"));
    }

    @Test
    void keptSlotIsGivenBackWhenTheAgvLeaves() {
        idle("AGV-B01", 10.0);
        ChargeOrder o = m.decide(flat).get(0);
        m.fail("AGV-B01", o.stationId());
        m.onReport("AGV-B01", 50.0, false, o.stationId(), false); // 아직 그 자리
        assertEquals(1, m.pool().occupied("CH-B"));
        m.onReport("AGV-B01", 50.0, false, null, true); // 떠났다(lastNodeId 가 충전기 노드가 아니다)
        assertEquals(0, m.pool().occupied("CH-B"));
    }

    @Test
    void waitingAgvDoesNotGetTheSlotUnderAStandingFailedAgv() {
        idle("AGV-B01", 10.0);
        idle("AGV-B02", 11.0);
        idle("AGV-B03", 12.0);
        List<ChargeOrder> first = m.decide(flat);
        assertEquals(ChargeState.WAITING, m.state("AGV-B03"));
        String station = first.stream().filter(o -> o.agvId().equals("AGV-B01")).findFirst().orElseThrow().stationId();
        m.fail("AGV-B01", station);
        assertTrue(m.decide(flat).isEmpty(), "서 있는 AGV 가 있는 자리는 대기 AGV 에게 주지 않는다");
        assertEquals(ChargeState.WAITING, m.state("AGV-B03"));
        m.onReport("AGV-B01", 50.0, false, null, false); // 떠남 → 돌려줌
        List<ChargeOrder> next = m.decide(flat);
        assertEquals(1, next.size());
        assertEquals("AGV-B03", next.get(0).agvId());
        assertEquals(station, next.get(0).stationId());
    }

    @Test
    void rejudgingAFailedStandingAgvKeepsTheSameSlot() {
        idle("AGV-B01", 10.0);
        ChargeOrder o = m.decide(flat).get(0);
        m.fail("AGV-B01", o.stationId());
        m.onReport("AGV-B01", 10.0, false, o.stationId(), false);
        assertEquals(ChargeState.NEEDED, m.state("AGV-B01"));
        String other = o.stationId().equals("ST-CHB-1") ? "ST-CHB-2" : "ST-CHB-1";
        ChargerPool.Distance preferOther = (agv, c) -> OptionalDouble.of(c.stationId().equals(other) ? 0 : 99);
        List<ChargeOrder> again = m.decide(preferOther);
        assertEquals(o.stationId(), again.get(0).stationId(), "더 가까운 다른 자리가 있어도 서 있는 자리를 쓴다");
        assertEquals(1, m.pool().occupied("CH-B"));
    }

    @Test
    void failingTwiceWhileStandingStillHoldsOneSlot() {
        idle("AGV-B01", 10.0);
        ChargeOrder o = m.decide(flat).get(0);
        m.fail("AGV-B01", o.stationId());
        m.fail("AGV-B01", o.stationId());
        assertEquals(1, m.pool().occupied("CH-B"));
    }
}
