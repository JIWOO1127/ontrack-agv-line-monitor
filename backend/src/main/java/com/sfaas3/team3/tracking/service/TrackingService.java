package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.domain.ProductionSummary;
import com.sfaas3.team3.tracking.domain.StateDurations;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.dto.AgvStateMessage;
import com.sfaas3.team3.tracking.dto.EquipStatusMessage;
import com.sfaas3.team3.tracking.dto.IncomingMessage;
import com.sfaas3.team3.tracking.dto.LineStatusMessage;
import com.sfaas3.team3.tracking.dto.MessageParser;
import com.sfaas3.team3.tracking.dto.RejectReason;
import com.sfaas3.team3.tracking.dto.RejectedMessageException;
import com.sfaas3.team3.tracking.dto.VehicleEventMessage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 수집·실적(M8)의 입구. MQTT 메시지 하나를 받아 검사하고 상태에 반영한다.
 * 3단계에서 MessageSubscriber가 이 handle()을 부른다.
 *
 * 처리 순서: 파싱 → 검사 → 시계 차이 기록 → 미래 시각 → 중복 → 반영.
 * 중복 확인을 검사 뒤에 두어, 거부된 메시지의 msg_id는 기억하지 않는다.
 */
public class TrackingService {

    private static final Logger log = LoggerFactory.getLogger(TrackingService.class);
    /** 미래 시각 허용 오차. 이보다 더 미래인 ts는 거부한다 (decision D-009) */
    static final Duration MAX_FUTURE = Duration.ofSeconds(5);
    /** 차량 이벤트는 보낸 설비 ID가 없으므로 토픽 하나를 보낸 곳으로 본다 */
    public static final String VEHICLE_EVENT_SOURCE = "vehicle-event";

    private final Clock clock;
    /** 이 시간 동안 status·state가 안 오면 통신 끊김. 운영 기준 값이라 코드에 숫자를 두지 않는다 (decision D-032) */
    private final Duration commLostAfter;
    private final MessageParser parser = new MessageParser();
    private final MessageValidator validator;
    private final DuplicateFilter duplicates = new DuplicateFilter();
    private final VehicleTracker vehicles;
    private final EquipmentTracker equipments = new EquipmentTracker();
    private final LineTracker lines = new LineTracker();
    private final AgvTracker agvs = new AgvTracker();
    // 거부 이유별 개수. 거부된 메시지는 표에 저장하지 않고 로그와 개수로만 남긴다 (decision D-010)
    private final Map<RejectReason, AtomicLong> rejected = new ConcurrentHashMap<>();
    // 보낸 곳별 최근 시계 차이(수신 시각 − ts). 어느 PC 시계가 틀렸는지 찾는 데 쓴다 (decision D-013)
    private final Map<String, Duration> clockSkews = new ConcurrentHashMap<>();

    public TrackingService(MasterData masterData, Clock clock) {
        this.clock = clock;
        this.commLostAfter = masterData.commLostAfter();
        this.validator = new MessageValidator(masterData);
        this.vehicles = new VehicleTracker(masterData);
    }

    /**
     * synchronized: 메시지 하나의 처리(중복 기억 + 여러 상태 갱신)가 다른 처리와 섞이지 않게 한다.
     */
    public synchronized HandleResult handle(String topic, String payload) {
        try {
            IncomingMessage message = parser.parse(topic, payload);
            Instant ts = validator.validate(message);
            Instant receivedAt = clock.instant();
            clockSkews.put(sourceOf(message), Duration.between(ts, receivedAt)); // 미래 시각 거부 전에 기록
            rejectIfFuture(ts, receivedAt);
            if (!duplicates.firstTime(dedupKey(message))) {
                return HandleResult.duplicate(); // 이미 반영한 메시지: 상태를 건드리지 않는다
            }
            apply(message, ts, receivedAt);
            return HandleResult.accepted();
        } catch (RejectedMessageException e) {
            rejected.computeIfAbsent(e.reason(), r -> new AtomicLong()).incrementAndGet();
            log.warn("메시지 거부 topic={} {}", topic, e.getMessage());
            return HandleResult.rejected(e.reason());
        }
    }

    /** 정확히 5초는 받는다. 5초를 "넘으면" 거부 */
    private static void rejectIfFuture(Instant ts, Instant receivedAt) {
        if (ts.isAfter(receivedAt.plus(MAX_FUTURE))) {
            throw new RejectedMessageException(RejectReason.FUTURE_TS,
                    "ts=" + ts + " 수신=" + receivedAt + " (허용 " + MAX_FUTURE.toSeconds() + "초)");
        }
    }

    /**
     * 통신 끊김 판정. 마지막으로 받은 지 판정 시간(운영 기준) 이상 지난 설비·라인·AGV를 끊김으로 바꾼다.
     * 3단계에서 1초마다 부른다.
     */
    public synchronized void checkCommLost() {
        Instant now = clock.instant();
        Instant silentSince = now.minus(commLostAfter);
        equipments.checkCommLost(silentSince, now);
        lines.checkCommLost(silentSince);
        agvs.checkCommLost(silentSince);
    }

    private void apply(IncomingMessage message, Instant ts, Instant receivedAt) {
        switch (message) {
            case EquipStatusMessage m -> equipments.apply(m, ts, receivedAt);
            case LineStatusMessage m -> lines.apply(m, ts, receivedAt);
            case VehicleEventMessage m -> vehicles.apply(m, ts);
            case AgvStateMessage m -> agvs.apply(m, ts, receivedAt);
        }
    }

    public ProductionSummary production() {
        return vehicles.summary();
    }

    public Optional<Vehicle> vehicle(String bodyNo) {
        return vehicles.find(bodyNo);
    }

    public Optional<EquipmentState> equipment(String equipId) {
        return equipments.find(equipId);
    }

    public Optional<AgvStatus> agv(String agvId) {
        return agvs.find(agvId);
    }

    public Optional<LineState> line(String zoneId) {
        return lines.find(zoneId);
    }

    /** 상태별 누적 시간과 가동률. 지금 진행 중인 상태 시간도 포함한다. */
    public Optional<StateDurations> equipmentDurations(String equipId) {
        return equipments.durations(equipId, clock.instant());
    }

    /** 설비 상태가 바뀐 기록. 오래된 것부터, 최근 20개 */
    public List<EquipmentEvent> equipmentHistory(String equipId) {
        return equipments.history(equipId);
    }

    /** 보낸 곳의 최근 시계 차이(수신 시각 − ts). 양수 = 늦게 도착, 음수 = 보낸 PC 시계가 빠름 */
    public Optional<Duration> clockSkew(String sourceId) {
        return Optional.ofNullable(clockSkews.get(sourceId));
    }

    public long rejectedCount(RejectReason reason) {
        AtomicLong count = rejected.get(reason);
        return count == null ? 0 : count.get();
    }

    public long rejectedCount() {
        return rejected.values().stream().mapToLong(AtomicLong::get).sum();
    }

    /** 시계 차이를 기록할 보낸 곳: 설비·구역·AGV ID, 차량 이벤트는 토픽 하나 */
    private static String sourceOf(IncomingMessage message) {
        return switch (message) {
            case EquipStatusMessage m -> m.equipId();
            case LineStatusMessage m -> m.zoneId();
            case VehicleEventMessage m -> VEHICLE_EVENT_SOURCE;
            case AgvStateMessage m -> m.serialNumber();
        };
    }

    /**
     * 중복 판단 키. OnTrack 메시지는 msg_id.
     * AGV(VDA 5050)는 msg_id가 없어 serialNumber + headerId + timestamp.
     * headerId만 보면 AGV를 다시 켰을 때(0부터 다시 셈) 새 메시지를 중복으로 버린다 (decision D-029).
     */
    private static String dedupKey(IncomingMessage message) {
        return switch (message) {
            case EquipStatusMessage m -> m.msgId();
            case LineStatusMessage m -> m.msgId();
            case VehicleEventMessage m -> m.msgId();
            case AgvStateMessage m -> "agv:" + m.serialNumber() + ":" + m.headerId() + ":" + m.timestamp();
        };
    }
}
