package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.dto.AlertResponse;
import com.sfaas3.team3.alert.dto.AlertResponse.NoteResponse;
import com.sfaas3.team3.common.exception.RequestValidationException;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 경보 음성 안내 문구 (T3-70, docs/api/alerts.md). 경보 종류·대상·단계와 핵심 확인 사항만 말한다.
 * 언어별 검수한 템플릿이 기본이고, Ollama는 AGV 통신 끊김의 첫 문장만 바꿀 수 있다(허용 문장 목록과 맞을 때만).
 * DB의 원인·조치 원문은 읽지 않는다. 대상 ID·노드 같은 값은 형식이 맞을 때만 넣어 음성 명령처럼 읽히지 않게 한다.
 */
@Service
public class AlertBriefingService {

    private static final Logger log = LoggerFactory.getLogger(AlertBriefingService.class);
    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9_.-]{1,40}$");
    private static final Pattern NODE = Pattern.compile("^끊기기 직전 위치: 노드 ([A-Za-z0-9_.-]{1,40})$");
    private static final Pattern TIME = Pattern.compile("서버 마지막 수신 ([0-9]{2}:[0-9]{2}:[0-9]{2})$");
    private static final Pattern TRANSFER =
            Pattern.compile("운반 중 ([A-Za-z0-9_.-]{1,40} · 단계 [A-Z_]{1,40})");
    private static final Pattern KO_OPENING = Pattern.compile(
            "(?:\\{agv\\}(?:의)? 통신이 끊겼습니다|\\{agv\\}(?:의)? 통신 신호가 끊겼습니다|"
            + "\\{agv\\}(?:의)? 통신이 중단되었습니다)\\.");
    private static final Pattern EN_OPENING = Pattern.compile(
            "(?:Communication with \\{agv\\} (?:was lost|has been lost)|"
            + "\\{agv\\} (?:lost communication|is no longer communicating))\\.");

    private static final Map<String, Phrases> PHRASES = Map.of(
            "ko", new Phrases("주의.", "위험.", "대상",
                    "메인 라인 정지 권고입니다. 대상 %s.", "남은 여유는 %d초입니다.", "BF를 비울 수 없습니다.",
                    "현재 자료로 판단할 수 없습니다. 관리자 확인이 필요합니다.",
                    "메인 라인 정지 위험 확인이 필요합니다. 대상 %s.", "직전 판정을 유지합니다.",
                    "BF와 차체 AGV의 상태와 통신을 확인하세요.",
                    "BF와 차체 AGV를 확인하고 작업자 HMI에서 정지 여부를 판단하세요.",
                    "검사 라인 대기 권고입니다. 대상 %s. 곧 들어올 차가 없습니다. 검사 라인 컨베이어 정지 여부를 확인하세요.",
                    "%s 라인이 막혔습니다. 현장에서 라인 상태를 확인하세요.",
                    "설비 %s 고장입니다. 설비 상태를 확인하세요.",
                    "인버터 %s 트립입니다. 인버터와 컨베이어를 확인하세요.",
                    "설비 %s의 통신이 끊겼습니다. 설비 네트워크 연결을 확인하세요.",
                    "%s 라인 신호가 끊겼습니다. 라인 신호 연결을 확인하세요.",
                    new Wording("{agv}의 통신이 끊겼습니다.", KO_OPENING, "마지막 확인 노드는 %s입니다.",
                            "마지막 확인 노드를 알 수 없습니다.", "서버 마지막 수신 시각은 %s입니다.",
                            "통신이 끊기기 직전 작업: %s.", " · 단계 ",
                            "현장 확인이 필요합니다. AGV와 적재 상태를 확인해 주세요.")),
            "en", new Phrases("Warning.", "Critical.", "the target",
                    "Main line stop recommendation for %s.", "The remaining margin is %d seconds.",
                    "The buffer cannot be cleared.",
                    "Current data is not enough to judge. An administrator check is required.",
                    "Main line stop risk at %s needs a check.", "The previous judgment is kept.",
                    "Check the status and communication of the buffer and body AGVs.",
                    "Check the buffer and body AGVs, then decide whether to stop the line from the operator HMI.",
                    "Inspection line idle recommendation for %s. No vehicle is expected soon. "
                            + "Check whether to stop the inspection conveyor.",
                    "Line %s is blocked. Check the line on site.",
                    "Equipment %s has a fault. Check the equipment status.",
                    "Inverter trip on %s. Check the inverter and conveyor.",
                    "Communication with equipment %s was lost. Check the equipment network connection.",
                    "The line signal from %s was lost. Check the line signal connection.",
                    new Wording("Communication with {agv} was lost.", EN_OPENING, "The last known node was %s.",
                            "The last known node is unknown.", "The server last received a signal at %s Korea time.",
                            "Task before the disconnect: %s.", ", stage ",
                            "An on-site check is required. Check the AGV and its load.")),
            "ja", new Phrases("注意。", "重大。", "対象",
                    "%sでメインライン停止推奨です。", "残り余裕時間は%d秒です。", "BFを解消できません。",
                    "現在のデータでは判断できません。管理者の確認が必要です。",
                    "%sでメインライン停止リスクの確認が必要です。", "直前の判定を維持します。",
                    "BFと車体AGVの状態と通信を確認してください。",
                    "BFと車体AGVを確認し、作業者用HMIで停止するか判断してください。",
                    "%sで検査ライン待機推奨です。しばらく車両は到着しません。検査コンベヤを停止するか確認してください。",
                    "%sラインが閉塞しています。現場でラインを確認してください。",
                    "設備%sが故障しています。設備の状態を確認してください。",
                    "%sでインバータトリップが発生しました。インバータとコンベヤを確認してください。",
                    "設備%sとの通信が切断されました。設備のネットワーク接続を確認してください。",
                    "%sラインの信号が途絶えました。ライン信号の接続を確認してください。",
                    new Wording("{agv}との通信が切断されました。",
                            Pattern.compile("\\{agv\\}(?:との通信が(?:切断されました|途絶えました)|の通信が途絶えました)。"),
                            "最後に確認したノードは%sです。", "最後に確認したノードは不明です。",
                            "サーバーの最終受信時刻は韓国時間の%sです。", "通信切断直前の作業は%sです。", "、段階 ",
                            "現場でAGVと積載状態を確認してください。")),
            "zh-CN", new Phrases("警告。", "严重。", "对象",
                    "%s主线停线建议。", "剩余裕量为%d秒。", "无法清空BF。",
                    "当前数据无法判断。需要管理员确认。",
                    "%s主线停线风险需要确认。", "维持上一次判定。",
                    "请检查BF和车身AGV的状态与通信。",
                    "请检查BF和车身AGV，并通过操作员HMI判断是否停线。",
                    "%s检查线待机建议。短时间内无车辆到达。请确认是否停止检查线输送机。",
                    "%s产线阻塞。请到现场检查产线。",
                    "设备%s故障。请检查设备状态。",
                    "%s变频器跳闸。请检查变频器和输送机。",
                    "与设备%s的通信已中断。请检查设备网络连接。",
                    "%s产线信号中断。请检查产线信号连接。",
                    new Wording("与{agv}的通信已中断。",
                            Pattern.compile("(?:与\\{agv\\}的通信已中断|\\{agv\\}的通信已中断|\\{agv\\}已失去通信)。"),
                            "最后确认的节点为%s。", "最后确认的节点未知。", "服务器最后接收时间为韩国时间%s。",
                            "断开前的任务为%s。", "，阶段 ", "请到现场检查AGV及其载货状态。")),
            "vi", new Phrases("Cảnh báo.", "Nghiêm trọng.", "đối tượng",
                    "Khuyến nghị dừng dây chuyền chính tại %s.", "Thời gian dư còn lại là %d giây.",
                    "Không thể giải phóng BF.",
                    "Dữ liệu hiện tại không đủ để đánh giá. Cần quản trị viên kiểm tra.",
                    "Cần kiểm tra nguy cơ dừng dây chuyền chính tại %s.", "Giữ nguyên đánh giá trước đó.",
                    "Hãy kiểm tra trạng thái và kết nối của BF và AGV thân xe.",
                    "Hãy kiểm tra BF và AGV thân xe, rồi quyết định có dừng dây chuyền trên HMI vận hành hay không.",
                    "Khuyến nghị chờ dây chuyền kiểm tra tại %s. Sắp tới không có xe đến. "
                            + "Hãy kiểm tra có cần dừng băng tải kiểm tra không.",
                    "Dây chuyền %s bị chặn. Hãy kiểm tra dây chuyền tại hiện trường.",
                    "Thiết bị %s bị lỗi. Hãy kiểm tra trạng thái thiết bị.",
                    "Biến tần %s bị ngắt. Hãy kiểm tra biến tần và băng tải.",
                    "Mất kết nối với thiết bị %s. Hãy kiểm tra kết nối mạng của thiết bị.",
                    "Mất tín hiệu dây chuyền %s. Hãy kiểm tra kết nối tín hiệu dây chuyền.",
                    new Wording("Mất kết nối với {agv}.",
                            Pattern.compile("(?:Mất kết nối với \\{agv\\}|\\{agv\\} đã mất kết nối)\\."),
                            "Nút xác nhận cuối cùng là %s.", "Không rõ nút xác nhận cuối cùng.",
                            "Máy chủ nhận tín hiệu lần cuối lúc %s giờ Hàn Quốc.",
                            "Tác vụ trước khi mất kết nối: %s.", ", giai đoạn ",
                            "Cần kiểm tra tại hiện trường. Hãy kiểm tra AGV và hàng đang chở.")));

    private final OllamaAlertClient ollama;

    public AlertBriefingService(OllamaAlertClient ollama) {
        this.ollama = ollama;
    }

    public Briefing create(AlertResponse alert, String language) {
        Phrases phrases = language == null ? null : PHRASES.get(language);
        if (phrases == null) {
            throw new RequestValidationException("language", "지원하는 언어는 ko, en, ja, zh-CN, vi입니다.");
        }
        String severity = switch (String.valueOf(alert.level())) {
            case "CRITICAL" -> phrases.critical();
            case "WARNING" -> phrases.warning();
            default -> "";
        };
        String target = alert.target() != null && SAFE_ID.matcher(alert.target()).matches()
                ? alert.target() : phrases.unknownTarget();
        if ("COMM_LOST".equals(alert.type()) && "AGV".equals(alert.targetKind())) {
            return agvCommunicationLoss(alert, language, phrases.agv(), severity, target);
        }
        String body = switch (String.valueOf(alert.type())) {
            case "LINE_STOP_RISK" -> lineStopRisk(alert, phrases, target);
            case "INSPECTION_IDLE" -> phrases.inspectionIdle().formatted(target);
            case "LINE_BLOCKED" -> phrases.lineBlocked().formatted(target);
            case "EQUIP_FAULT" -> phrases.equipFault().formatted(target);
            case "INV_TRIP" -> phrases.invTrip().formatted(target);
            case "COMM_LOST" -> switch (alert.targetKind() == null ? "" : alert.targetKind()) {
                case "EQUIPMENT" -> phrases.equipmentCommLost().formatted(target);
                case "ZONE" -> phrases.zoneCommLost().formatted(target);
                default -> null;
            };
            default -> null;
        };
        if (body == null) {
            throw new RequestValidationException("id", "음성 안내를 지원하지 않는 경보입니다.");
        }
        return new Briefing(join(severity, body), "template");
    }

    private Briefing agvCommunicationLoss(AlertResponse alert, String language, Wording wording, String severity,
                                          String target) {
        Optional<String> generated = ollama.opening(language, wording.opening());
        Optional<String> opening = generated.filter(s -> wording.allowed().matcher(s).matches());
        if (generated.isPresent() && opening.isEmpty()) {
            log.warn("Ollama 경보 안내 응답이 허용 형식과 달라 기본 문구를 사용합니다: language={}", language);
        }
        String location = capture(alert, "AGV_LAST_NODE", NODE)
                .map(wording.location()::formatted).orElse(wording.unknownLocation());
        String time = capture(alert, "COMM_LOST", TIME)
                .map(wording.time()::formatted).orElse("");
        String task = capture(alert, "AGV_TRANSFER", TRANSFER)
                .map(transfer -> wording.task().formatted(transfer.replace(" · 단계 ", wording.stage()))).orElse("");
        String text = join(severity, opening.orElse(wording.opening()).replace("{agv}", target),
                location, time, task, wording.check());
        return new Briefing(text, opening.isPresent() ? "ollama" : "template");
    }

    /**
     * 정지 권고. 판단 불가(UNKNOWN, T3-87 4번)면 "정지 권고"·"정지 여부 판단"을 말하지 않고 관리자 확인을 말한다.
     * 단계가 CRITICAL로 유지된 판단 불가는 "직전 판정을 유지합니다"를 붙인다(화면 "확인 필요 · 직전 판정 유지"와 같은 뜻)
     */
    private static String lineStopRisk(AlertResponse alert, Phrases phrases, String target) {
        if ("UNKNOWN".equals(alert.marginState())) {
            String held = "CRITICAL".equals(alert.level()) ? phrases.heldJudgment() : "";
            return String.join(" ", phrases.lineStopUnknown().formatted(target), held, phrases.unknownMargin(),
                    phrases.unknownCheck());
        }
        return String.join(" ", phrases.lineStopRisk().formatted(target), margin(alert, phrases),
                phrases.lineStopCheck());
    }

    private static String margin(AlertResponse alert, Phrases phrases) {
        if (alert.marginS() != null) {
            return phrases.margin().formatted(alert.marginS());
        }
        return switch (String.valueOf(alert.marginState())) {
            case "CANNOT_CLEAR" -> phrases.cannotClear();
            default -> "";
        };
    }

    private static String join(String... parts) {
        return String.join(" ", parts).replaceAll(" +", " ").strip();
    }

    private static Optional<String> capture(AlertResponse alert, String code, Pattern pattern) {
        return alert.causes().stream().filter(note -> code.equals(note.code())).map(NoteResponse::message)
                .map(pattern::matcher).filter(matcher -> matcher.find()).map(matcher -> matcher.group(1)).findFirst();
    }

    public record Briefing(String text, String source) {
    }

    /** 언어 하나의 검수한 문구. %s = 대상 ID, %d = 남은 여유(초) */
    private record Phrases(String warning, String critical, String unknownTarget, String lineStopRisk,
                           String margin, String cannotClear, String unknownMargin, String lineStopUnknown,
                           String heldJudgment, String unknownCheck, String lineStopCheck, String inspectionIdle,
                           String lineBlocked, String equipFault, String invTrip, String equipmentCommLost,
                           String zoneCommLost, Wording agv) {
    }

    private record Wording(String opening, Pattern allowed, String location, String unknownLocation,
                           String time, String task, String stage, String check) {
    }
}
