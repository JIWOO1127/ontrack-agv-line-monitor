package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.AlertType;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.dto.AgvStateMessage.Load;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * AGV 통신 끊김(COMM_LOST) 경보의 원인·조치 문구 (T3-61). 순수 Java.
 * 모두 "통신이 끊기기 직전"에 서버가 가진 정보다. 응답 모양은 그대로 두고 causes·actions 줄로만 보탠다.
 *
 * 운반 중 판단: order_id는 작업을 끝내도 AGV state에 남는다(VDA 5050). 그래서 order_id로 찾은 FMS task가
 * 끝나지 않았고(COMPLETED·CANCELLED·FAILED 아님), 이 AGV에 배정돼 있고, 남은 노드가 1개 이상일 때만 "운반 중"으로 본다.
 * 둘 중 하나라도 모르거나 서로 맞지 않으면 "확인 불가"로 쓴다. 끝난 작업은 운반 중으로 쓰지 않는다.
 *
 * 차체 번호는 둘을 나눠 쓴다: "작업 차체"는 FMS task의 body_no(운반하기로 한 차, 싣기 전일 수 있음),
 * "적재(AGV 보고)"는 AGV state의 loads(AGV가 싣고 있다고 보고한 것).
 */
final class AgvCommLostNotes {

    /** 마지막 확인 노드(위치) */
    static final String AGV_LAST_NODE = "AGV_LAST_NODE";
    /** 끊기기 직전 운반 중이던 작업 */
    static final String AGV_TRANSFER = "AGV_TRANSFER";
    /** 끊기기 직전 운반 중이 아니었음(주문 없음, 또는 마지막 작업이 끝남) */
    static final String AGV_NO_TRANSFER = "AGV_NO_TRANSFER";
    /** 운반 중인지 확인할 수 없음(작업 정보 부족, 남은 노드 모름, 서로 맞지 않음) */
    static final String AGV_TASK_UNKNOWN = "AGV_TASK_UNKNOWN";
    /** AGV가 보고한 적재물 */
    static final String AGV_LOAD = "AGV_LOAD";
    /** 조치: 현장 확인 필요 */
    static final String FIELD_CHECK = "FIELD_CHECK";

    private static final DateTimeFormatter HMS =
            DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).withZone(ZoneId.of("Asia/Seoul"));

    private enum Transfer { IN_PROGRESS, NONE, UNKNOWN }

    private record TaskView(Transfer transfer, String code, String message) {
    }

    private AgvCommLostNotes() {
    }

    /** @param task s.orderId()로 찾은 FMS task. 없으면(받은 적 없음, 보관 시간이 지나 빠짐) null */
    static List<AlertNote> causes(AgvStatus s, FmsTask task) {
        TaskView view = taskView(s, task);
        List<AlertNote> causes = new ArrayList<>();
        causes.add(new AlertNote(AlertType.COMM_LOST.name(), s.agvId() + " 신호 없음 · 서버 마지막 수신 "
                + (s.lastReceivedAt() == null ? "기록 없음" : hms(s.lastReceivedAt()))));
        causes.add(new AlertNote(AGV_LAST_NODE, "끊기기 직전 위치: " + location(s)));
        causes.add(new AlertNote(view.code(), "끊기기 직전 작업: " + view.message()));
        causes.add(new AlertNote(AGV_LOAD, "끊기기 직전 적재(AGV 보고): " + loads(s.loads())));
        return causes;
    }

    static List<AlertNote> actions(AgvStatus s, FmsTask task) {
        TaskView view = taskView(s, task);
        StringBuilder m = new StringBuilder("현장 확인 필요: ").append(s.agvId());
        if (s.lastNodeId() != null) {
            m.append("을(를) 노드 ").append(s.lastNodeId()).append(" 부근에서 확인");
        } else {
            m.append(" 마지막 위치 모름 · 현장에서 AGV를 찾아 확인");
        }
        switch (view.transfer()) {
            case IN_PROGRESS -> m.append(" · 작업 ").append(task.taskId()).append(" 운반 상태와 차체 적재 확인");
            case UNKNOWN -> m.append(" · 운반 작업 진행 여부 확인");
            case NONE -> {
                if (!s.loads().isEmpty()) {
                    m.append(" · 적재물 확인");
                }
            }
        }
        return List.of(new AlertNote(FIELD_CHECK, m.toString()));
    }

    private static TaskView taskView(AgvStatus s, FmsTask task) {
        String order = s.orderId();
        Integer rem = s.remainingNodes();
        if (order == null) {
            return new TaskView(Transfer.NONE, AGV_NO_TRANSFER, "운반 중 아님 (AGV가 받은 주문 없음)");
        }
        if (task == null) {
            if (rem != null && rem == 0) {
                return new TaskView(Transfer.NONE, AGV_NO_TRANSFER,
                        "운반 중 아님 (마지막 주문 " + order + " 노드를 모두 지남)");
            }
            return new TaskView(Transfer.UNKNOWN, AGV_TASK_UNKNOWN,
                    "확인 불가 (주문 " + order + "의 FMS 작업 정보 없음 · 남은 노드 " + count(rem) + ")");
        }
        if (task.finished()) {
            return new TaskView(Transfer.NONE, AGV_NO_TRANSFER,
                    "운반 중 아님 (마지막 작업 " + task.taskId() + " " + task.status() + ")");
        }
        if (task.agvId() != null && !task.agvId().equals(s.agvId())) {
            return new TaskView(Transfer.UNKNOWN, AGV_TASK_UNKNOWN,
                    "확인 불가 (작업 " + task.taskId() + "이(가) " + task.agvId() + "에 배정됨)");
        }
        if (rem == null || rem == 0) {
            String why = rem == null ? "남은 노드 모름" : "AGV는 주문 노드를 모두 지남";
            return new TaskView(Transfer.UNKNOWN, AGV_TASK_UNKNOWN, "진행 여부 확인 불가 (작업 " + task.taskId()
                    + " · 단계 " + task.status() + " · " + why + bodyPart(task) + ")");
        }
        return new TaskView(Transfer.IN_PROGRESS, AGV_TRANSFER, "운반 중 " + task.taskId() + " · 단계 "
                + task.status() + " · 남은 노드 " + rem + bodyPart(task));
    }

    private static String bodyPart(FmsTask task) {
        return " · 작업 차체 " + (task.bodyNo() == null ? "모름" : task.bodyNo());
    }

    private static String location(AgvStatus s) {
        if (s.lastNodeId() != null) {
            return "노드 " + s.lastNodeId();
        }
        if (s.x() != null && s.y() != null) {
            return String.format(Locale.ROOT, "노드 모름 (좌표 x=%.1f y=%.1f)", s.x(), s.y());
        }
        return "모름";
    }

    private static String loads(List<Load> loads) {
        if (loads.isEmpty()) {
            return "없음";
        }
        return loads.stream().map(AgvCommLostNotes::load).collect(Collectors.joining(" · "));
    }

    private static String load(Load l) {
        String kind = switch (l.loadType() == null ? "" : l.loadType()) {
            case "BODY" -> "차체";
            case "KIT" -> "키트";
            case "" -> "적재물";
            default -> l.loadType();
        };
        return kind + " " + (l.loadId() == null ? "(번호 없음)" : l.loadId());
    }

    private static String count(Integer n) {
        return n == null ? "모름" : String.valueOf(n);
    }

    private static String hms(Instant t) {
        return HMS.format(t);
    }
}
