package com.sfaas3.team3.fms.task.domain;

import java.time.Instant;

/**
 * 차체 운반 한 건. 차 한 대에 두 건: leg 1(BF → 셀), leg 2(셀 → 검사).
 * 변경은 {@link TaskBoard} 만 한다(단일 writer). 외부에는 getter 만 노출한다.
 *
 * <p>task_id = VDA 5050 orderId (T3-10 §2). ID 형식은 <b>가정</b>: {@code {planId}-{seq}-{unit}-L{leg}}.
 */
public final class Task {
    private final TaskType type;
    private final String taskId;
    private final String planId;
    private final int planSeq;
    private final int unit;
    private final int leg;
    private String spec;
    private int priority;
    private Instant plannedStart;
    private String vehicleNo;
    private String source;       // 스테이션 ID. leg 2 는 leg 1 의 목적 셀이 정해지면 채워진다
    private String destination;  // leg 1 은 배정 때 셀이 정해진다
    private TaskStatus status = TaskStatus.PLANNED;
    private boolean ready;
    private String agvId;
    private TaskStatus suspendedStatus;
    private String blockCause;
    private long revision;
    private String kitZone;      // KIT_SUPPLY 만: 공급받는 셀 구역(`S2`)
    private String kitCode;      // KIT_SUPPLY 만
    private int qty;             // KIT_SUPPLY 만: 공급 수량
    private String prevAgvId;    // 통신 끊김으로 다른 AGV 에 넘겼을 때 이전 AGV
    private int orderUpdateId;   // 재배정할 때마다 1 올린다(새 AGV 에 보내는 order 의 orderUpdateId)
    private boolean reassignable; // BLOCKED(AGV_LOST) 인 task 를 다른 AGV 에 넘겨도 되는 것으로 판정했다
    private Instant loadingStartedAt; // LOADING 으로 간 시각(pickup_eta_s 계산용). 재배정하면 지운다

    /** 지금 값을 그대로 복사한 불변 용도 스냅샷(건너뛴 단계를 그 시점 값으로 발행하려고 쓴다). */
    Task(Task o) {
        this.type = o.type; this.taskId = o.taskId; this.planId = o.planId; this.planSeq = o.planSeq;
        this.unit = o.unit; this.leg = o.leg; this.spec = o.spec; this.priority = o.priority;
        this.plannedStart = o.plannedStart; this.vehicleNo = o.vehicleNo; this.source = o.source;
        this.destination = o.destination; this.status = o.status; this.ready = o.ready; this.agvId = o.agvId;
        this.suspendedStatus = o.suspendedStatus; this.blockCause = o.blockCause; this.revision = o.revision;
        this.kitZone = o.kitZone; this.kitCode = o.kitCode; this.qty = o.qty; this.prevAgvId = o.prevAgvId;
        this.orderUpdateId = o.orderUpdateId; this.reassignable = o.reassignable;
        this.loadingStartedAt = o.loadingStartedAt;
    }

    Task(String planId, int planSeq, int unit, int leg, String spec, int priority, Instant plannedStart,
            String source, String destination) {
        this(planId, planSeq, unit, leg, spec, priority, plannedStart, source, destination, 1);
    }

    /**
     * @param startRevision 이 task 의 첫 revision. 처음 내보내는 메시지는 생성 기록이 한 번 더 올려서 startRevision+1 이다.
     *                      재시작해도 이전 실행보다 크게 하려고 TaskBoard 가 시작 시각 기반 값을 준다.
     */
    Task(String planId, int planSeq, int unit, int leg, String spec, int priority, Instant plannedStart,
            String source, String destination, long startRevision) {
        this.type = TaskType.BODY_TRANSFER;
        this.revision = startRevision;
        this.planId = planId;
        this.planSeq = planSeq;
        this.unit = unit;
        this.leg = leg;
        this.taskId = idOf(planId, planSeq, unit, leg);
        this.spec = spec;
        this.priority = priority;
        this.plannedStart = plannedStart;
        this.source = source;
        this.destination = destination;
    }

    /** 키트 공급 task. 계획·차량·leg 가 없다(planId null, planSeq·unit·leg 0). */
    Task(String taskId, String zone, String kitCode, int qty, String source, String destination,
            long startRevision) {
        this.type = TaskType.KIT_SUPPLY;
        this.revision = startRevision;
        this.taskId = taskId;
        this.planId = null;
        this.planSeq = 0;
        this.unit = 0;
        this.leg = 0;
        this.kitZone = zone;
        this.kitCode = kitCode;
        this.qty = qty;
        this.source = source;
        this.destination = destination;
        this.ready = true; // 재고 부족이 곧 출발 조건
    }

    static String idOf(String planId, int seq, int unit, int leg) {
        return planId + "-" + seq + "-" + unit + "-L" + leg;
    }

    public TaskType type() { return type; }
    public String kitZone() { return kitZone; }
    public String kitCode() { return kitCode; }
    public int qty() { return qty; }
    public String taskId() { return taskId; }
    public String planId() { return planId; }
    public int planSeq() { return planSeq; }
    public int unit() { return unit; }
    public int leg() { return leg; }
    public String spec() { return spec; }
    public int priority() { return priority; }
    public Instant plannedStart() { return plannedStart; }
    public String vehicleNo() { return vehicleNo; }
    public String source() { return source; }
    public String destination() { return destination; }
    public TaskStatus status() { return status; }
    /** 출발 조건이 충족되었는가(leg 1: 차가 BF 도착, leg 2: 셀 단계 END+OK). */
    public boolean ready() { return ready; }
    public String agvId() { return agvId; }
    public String blockCause() { return blockCause; }
    public long revision() { return revision; }
    public String prevAgvId() { return prevAgvId; }
    public int orderUpdateId() { return orderUpdateId; }
    public boolean reassignable() { return reassignable; }
    public Instant loadingStartedAt() { return loadingStartedAt; }

    /** 같은 차를 이루는 두 task 를 묶는 키. */
    String unitKey() {
        return planId + "|" + planSeq + "|" + unit;
    }

    boolean holdsAgv() {
        return status == TaskStatus.BLOCKED || TaskStatus.RUNNING.contains(status);
    }

    // ---- TaskBoard 전용 변경자
    void setSpec(String v) { spec = v; }
    void setPriority(int v) { priority = v; }
    void setPlannedStart(Instant v) { plannedStart = v; }
    void setVehicleNo(String v) { vehicleNo = v; }
    void setSource(String v) { source = v; }
    void setDestination(String v) { destination = v; }
    void setReady(boolean v) { ready = v; }
    void setAgvId(String v) { agvId = v; }
    void setStatus(TaskStatus v) { status = v; }
    void setSuspendedStatus(TaskStatus v) { suspendedStatus = v; }
    public TaskStatus suspendedStatus() { return suspendedStatus; }
    void bumpOrderUpdateId() { orderUpdateId++; }
    void setBlockCause(String v) { blockCause = v; }
    void bump() { revision++; }
    void setReassignable(boolean v) { reassignable = v; }
    void bumpOrderUpdate() { orderUpdateId++; } // T3-42: horizon 갱신마다 올린다(재배정과 같은 하나의 증가 값)
    void setLoadingStartedAt(Instant v) { loadingStartedAt = v; }
    void reassignTo(String agvId) {
        prevAgvId = this.agvId;
        orderUpdateId++;
        reassignable = false;
        loadingStartedAt = null;
        this.agvId = agvId;
    }

    @Override
    public String toString() {
        return taskId + "[" + status + (agvId == null ? "" : "@" + agvId) + "]";
    }
}
