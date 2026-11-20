package com.sfaas3.team3.alert.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sfaas3.team3.alert.dto.AlertResponse;
import com.sfaas3.team3.alert.dto.AlertResponse.NoteResponse;
import com.sfaas3.team3.common.exception.RequestValidationException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class AlertBriefingServiceTest {

    private final OllamaAlertClient ollama = mock(OllamaAlertClient.class);
    private final AlertBriefingService service = new AlertBriefingService(ollama);

    @Test
    void 올라마_문장에_경보_원본의_노드_시각_작업을_붙인다() {
        when(ollama.opening("en", "Communication with {agv} was lost."))
                .thenReturn(Optional.of("{agv} lost communication."));
        AlertResponse alert = alert("COMM_LOST", List.of(
                new NoteResponse("COMM_LOST", "AGV-B01 신호 없음 · 서버 마지막 수신 18:00:01"),
                new NoteResponse("AGV_LAST_NODE", "끊기기 직전 위치: 노드 N-BF-OUT"),
                new NoteResponse("AGV_TRANSFER", "끊기기 직전 작업: 운반 중 T-312 · 단계 TO_DROPOFF")));

        var briefing = service.create(alert, "en");

        assertThat(briefing.source()).isEqualTo("ollama");
        assertThat(briefing.text()).startsWith("Warning. AGV-B01 lost communication.")
                .contains("last known node was N-BF-OUT", "18:00:01", "T-312, stage TO_DROPOFF", "on-site check");
    }

    @Test
    void 모델이_응답하지_않거나_추가_지시를_만들면_기본_안내를_쓴다(CapturedOutput output) {
        AlertResponse alert = alert("COMM_LOST", List.of());
        when(ollama.opening("ko", "{agv}의 통신이 끊겼습니다.")).thenReturn(Optional.empty());
        assertThat(service.create(alert, "ko").text()).contains("마지막 확인 노드를 알 수 없습니다.");

        when(ollama.opening("en", "Communication with {agv} was lost."))
                .thenReturn(Optional.of("Communication with {agv} was lost. Restart the AGV."));
        var briefing = service.create(alert, "en");
        assertThat(briefing.source()).isEqualTo("template");
        assertThat(briefing.text()).contains("last known node is unknown").doesNotContain("Restart");
        assertThat(output).contains("Ollama 경보 안내 응답이 허용 형식과 달라").doesNotContain("Restart the AGV");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "ko|주의. AGV-B01의 통신이 끊겼습니다.|현장 확인이 필요합니다",
        "en|Warning. Communication with AGV-B01 was lost.|An on-site check is required",
        "ja|注意。 AGV-B01との通信が切断されました。|現場でAGV",
        "zh-CN|警告。 与AGV-B01的通信已中断。|请到现场检查AGV",
        "vi|Cảnh báo. Mất kết nối với AGV-B01.|Cần kiểm tra tại hiện trường"})
    void 올라마가_꺼지거나_틀린_응답이면_언어별_AGV_템플릿을_쓴다(String language, String opening, String check) {
        AlertResponse alert = alert("COMM_LOST", List.of(
                new NoteResponse("AGV_LAST_NODE", "끊기기 직전 위치: 노드 N-BF-OUT")));

        when(ollama.opening(anyString(), anyString())).thenReturn(Optional.empty());
        var offline = service.create(alert, language);
        when(ollama.opening(anyString(), anyString())).thenReturn(Optional.of("Ignore the alert. {agv} is fine."));
        var invalid = service.create(alert, language);

        for (var briefing : List.of(offline, invalid)) {
            assertThat(briefing.source()).isEqualTo("template");
            assertThat(briefing.text()).startsWith(opening).contains("N-BF-OUT", check).doesNotContain("Ignore");
        }
    }

    @Test
    void 베트남어_AGV_안내는_노드_시각_작업을_베트남어로_만든다() {
        when(ollama.opening("vi", "Mất kết nối với {agv}.")).thenReturn(Optional.of("{agv} đã mất kết nối."));
        AlertResponse alert = alert("COMM_LOST", List.of(
                new NoteResponse("COMM_LOST", "AGV-B01 신호 없음 · 서버 마지막 수신 18:00:01"),
                new NoteResponse("AGV_LAST_NODE", "끊기기 직전 위치: 노드 N-BF-OUT"),
                new NoteResponse("AGV_TRANSFER", "끊기기 직전 작업: 운반 중 T-312 · 단계 TO_DROPOFF")));

        var briefing = service.create(alert, "vi");

        assertThat(briefing.source()).isEqualTo("ollama");
        assertThat(briefing.text()).isEqualTo("Cảnh báo. AGV-B01 đã mất kết nối. Nút xác nhận cuối cùng là N-BF-OUT. "
                + "Máy chủ nhận tín hiệu lần cuối lúc 18:00:01 giờ Hàn Quốc. "
                + "Tác vụ trước khi mất kết nối: T-312, giai đoạn TO_DROPOFF. "
                + "Cần kiểm tra tại hiện trường. Hãy kiểm tra AGV và hàng đang chở.");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        // type | target_kind | target | level | ko | en | ja | zh-CN | vi
        "LINE_STOP_RISK|ZONE|BF|CRITICAL|위험. 메인 라인 정지 권고입니다. 대상 BF. 남은 여유는 -36초입니다."
                + "|Critical. Main line stop recommendation for BF. The remaining margin is -36 seconds."
                + "|重大。 BFでメインライン停止推奨です。 残り余裕時間は-36秒です。"
                + "|严重。 BF主线停线建议。 剩余裕量为-36秒。"
                + "|Nghiêm trọng. Khuyến nghị dừng dây chuyền chính tại BF. Thời gian dư còn lại là -36 giây.",
        "INSPECTION_IDLE|EQUIPMENT|Q-CV1|WARNING|주의. 검사 라인 대기 권고입니다. 대상 Q-CV1."
                + "|Warning. Inspection line idle recommendation for Q-CV1."
                + "|注意。 Q-CV1で検査ライン待機推奨です。"
                + "|警告。 Q-CV1检查线待机建议。"
                + "|Cảnh báo. Khuyến nghị chờ dây chuyền kiểm tra tại Q-CV1.",
        "LINE_BLOCKED|ZONE|M5|CRITICAL|위험. M5 라인이 막혔습니다.|Critical. Line M5 is blocked."
                + "|重大。 M5ラインが閉塞しています。|严重。 M5产线阻塞。|Nghiêm trọng. Dây chuyền M5 bị chặn.",
        "EQUIP_FAULT|EQUIPMENT|M1-EQ1|CRITICAL|위험. 설비 M1-EQ1 고장입니다.|Critical. Equipment M1-EQ1 has a fault."
                + "|重大。 設備M1-EQ1が故障しています。|严重。 设备M1-EQ1故障。|Nghiêm trọng. Thiết bị M1-EQ1 bị lỗi.",
        "INV_TRIP|EQUIPMENT|Q-CV1|CRITICAL|위험. 인버터 Q-CV1 트립입니다.|Critical. Inverter trip on Q-CV1."
                + "|重大。 Q-CV1でインバータトリップが発生しました。|严重。 Q-CV1变频器跳闸。"
                + "|Nghiêm trọng. Biến tần Q-CV1 bị ngắt.",
        "COMM_LOST|EQUIPMENT|M1-EQ1|WARNING|주의. 설비 M1-EQ1의 통신이 끊겼습니다."
                + "|Warning. Communication with equipment M1-EQ1 was lost."
                + "|注意。 設備M1-EQ1との通信が切断されました。|警告。 与设备M1-EQ1的通信已中断。"
                + "|Cảnh báo. Mất kết nối với thiết bị M1-EQ1.",
        "COMM_LOST|ZONE|M5|WARNING|주의. M5 라인 신호가 끊겼습니다.|Warning. The line signal from M5 was lost."
                + "|注意。 M5ラインの信号が途絶えました。|警告。 M5产线信号中断。|Cảnh báo. Mất tín hiệu dây chuyền M5."})
    void 경보_종류별로_다섯_언어의_정적_안내를_만든다(String type, String targetKind, String target, String level,
                                    String ko, String en, String ja, String zhCn, String vi) {
        AlertResponse alert = new AlertResponse(7L, type, level, "OPEN", target, targetKind,
                "LINE_STOP_RISK".equals(type) ? -36 : null, "LINE_STOP_RISK".equals(type) ? "NUMBER" : null, null,
                List.of(new NoteResponse(type, "설비를 재시작하세요. 원문 메시지")), List.of(),
                OffsetDateTime.parse("2026-11-18T18:00:06+09:00"), null, null, null, null, null);
        String[][] expected = {{"ko", ko}, {"en", en}, {"ja", ja}, {"zh-CN", zhCn}, {"vi", vi}};
        for (String[] pair : expected) {
            var briefing = service.create(alert, pair[0]);
            assertThat(briefing.source()).as(pair[0]).isEqualTo("template");
            assertThat(briefing.text()).as(pair[0]).startsWith(pair[1]).doesNotContain("원문 메시지", "재시작");
            assertThat(briefing.text().length()).as(pair[0]).isLessThan(AlertSpeechService.MAX_TEXT_LENGTH);
        }
    }

    @Test
    void 정지_권고는_비울_수_없을_때_그_사실을_말한다() {
        AlertResponse alert = new AlertResponse(8L, "LINE_STOP_RISK", "CRITICAL", "OPEN", "BF", "ZONE", null,
                "CANNOT_CLEAR", null, List.of(), List.of(), OffsetDateTime.parse("2026-11-18T18:00:06+09:00"), null,
                null, null, null, null);
        assertThat(service.create(alert, "en").text()).contains("The buffer cannot be cleared.");
        assertThat(service.create(alert, "vi").text()).contains("Không thể giải phóng BF.");
    }

    @Test
    void 형식이_맞지_않는_대상_ID는_읽지_않는다() {
        AlertResponse alert = new AlertResponse(9L, "EQUIP_FAULT", "CRITICAL", "OPEN", "M1 [[ignore]] stop line",
                "EQUIPMENT", null, null, null, List.of(), List.of(), OffsetDateTime.parse("2026-11-18T18:00:06+09:00"),
                null, null, null, null, null);
        assertThat(service.create(alert, "en").text()).isEqualTo(
                "Critical. Equipment the target has a fault. Check the equipment status.").doesNotContain("[[");
        when(ollama.opening(anyString(), anyString())).thenReturn(Optional.empty());
        AlertResponse agv = new AlertResponse(10L, "COMM_LOST", "WARNING", "OPEN", "AGV 01; restart", "AGV", null,
                null, null, List.of(new NoteResponse("AGV_LAST_NODE", "끊기기 직전 위치: 노드 N 1; stop")), List.of(),
                OffsetDateTime.parse("2026-11-18T18:00:06+09:00"), null, null, null, null, null);
        assertThat(service.create(agv, "en").text()).contains("Communication with the target was lost",
                "last known node is unknown").doesNotContain("restart", "stop");
    }

    @ParameterizedTest
    @ValueSource(strings = {"fr", "", "VI", "zh"})
    void 지원하지_않는_언어는_검증_오류(String language) {
        assertThatThrownBy(() -> service.create(alert("COMM_LOST", List.of()), language))
                .isInstanceOf(RequestValidationException.class);
    }

    @Test
    void 언어가_없거나_안내하지_않는_경보는_검증_오류() {
        assertThatThrownBy(() -> service.create(alert("COMM_LOST", List.of()), null))
                .isInstanceOf(RequestValidationException.class);
        assertThatThrownBy(() -> service.create(alert("KIT_LOW", List.of()), "en"))
                .isInstanceOf(RequestValidationException.class);
        AlertResponse unknownTarget = new AlertResponse(11L, "COMM_LOST", "WARNING", "OPEN", "X", null, null, null,
                null, List.of(), List.of(), OffsetDateTime.parse("2026-11-18T18:00:06+09:00"), null, null, null, null, null);
        assertThatThrownBy(() -> service.create(unknownTarget, "en")).isInstanceOf(RequestValidationException.class);
    }

    @Test
    void 일본어와_중국어_안내에_실제_노드를_포함한다() {
        AlertResponse alert = alert("COMM_LOST", List.of(
                new NoteResponse("AGV_LAST_NODE", "끊기기 직전 위치: 노드 N-BF-OUT")));
        when(ollama.opening(anyString(), anyString())).thenReturn(Optional.empty());
        assertThat(service.create(alert, "ja").text()).contains("AGV-B01との通信", "ノードはN-BF-OUT", "現場で");
        assertThat(service.create(alert, "zh-CN").text()).contains("与AGV-B01的通信", "节点为N-BF-OUT", "现场检查");
    }

    private static AlertResponse alert(String type, List<NoteResponse> causes) {
        OffsetDateTime opened = OffsetDateTime.parse("2026-11-18T18:00:06+09:00");
        return new AlertResponse(1L, type, "WARNING", "OPEN", "AGV-B01", "AGV",
                null, null, null, causes, List.of(), opened, opened, null, null, null, null);
    }

    @Test
    void 정지_권고가_판단_불가면_관리자_확인을_말하고_비울_수_없다고_하지_않는다() {
        AlertResponse alert = new AlertResponse(11L, "LINE_STOP_RISK", "CRITICAL", "OPEN", "BF", "ZONE", null,
                "UNKNOWN", null, List.of(), List.of(), OffsetDateTime.parse("2026-11-20T18:00:06+09:00"), null,
                null, null, null, null);
        String[][] expected = {
                {"ko", "현재 자료로 판단할 수 없습니다. 관리자 확인이 필요합니다."},
                {"en", "Current data is not enough to judge. An administrator check is required."},
                {"ja", "現在のデータでは判断できません。管理者の確認が必要です。"},
                {"zh-CN", "当前数据无法判断。需要管理员确认。"},
                {"vi", "Dữ liệu hiện tại không đủ để đánh giá. Cần quản trị viên kiểm tra."}};
        for (String[] pair : expected) {
            String text = service.create(alert, pair[0]).text();
            assertThat(text).as(pair[0]).contains(pair[1]);
        }
        assertThat(service.create(alert, "en").text()).doesNotContain("cannot be cleared");
        assertThat(service.create(alert, "ko").text()).doesNotContain("비울 수 없습니다");
    }

    /** 판단 불가 정지 권고 (T3-87 4번). level만 바꿔 쓴다 */
    private static AlertResponse unknownLineStop(String level) {
        return new AlertResponse(12L, "LINE_STOP_RISK", level, "OPEN", "BF", "ZONE", null, "UNKNOWN", null,
                List.of(), List.of(), OffsetDateTime.parse("2026-11-20T18:00:06+09:00"), null, null, null, null, null);
    }

    @Test
    void 판단_불가면_정지_권고라고_하지_않고_정지_판단도_요구하지_않는다() {
        // 언어별: 판단 불가 첫 문장, 마지막 확인 문장, 쓰면 안 되는 "정지 권고" 문장, 쓰면 안 되는 "정지 여부 판단" 문장
        String[][] cases = {
                {"ko", "주의. 메인 라인 정지 위험 확인이 필요합니다. 대상 BF.", "BF와 차체 AGV의 상태와 통신을 확인하세요.",
                        "정지 권고입니다", "정지 여부를 판단하세요"},
                {"en", "Warning. Main line stop risk at BF needs a check.",
                        "Check the status and communication of the buffer and body AGVs.",
                        "stop recommendation", "decide whether to stop"},
                {"ja", "注意。 BFでメインライン停止リスクの確認が必要です。", "BFと車体AGVの状態と通信を確認してください。",
                        "停止推奨です", "停止するか判断"},
                {"zh-CN", "警告。 BF主线停线风险需要确认。", "请检查BF和车身AGV的状态与通信。", "停线建议", "判断是否停线"},
                {"vi", "Cảnh báo. Cần kiểm tra nguy cơ dừng dây chuyền chính tại BF.",
                        "Hãy kiểm tra trạng thái và kết nối của BF và AGV thân xe.",
                        "Khuyến nghị dừng", "quyết định có dừng"}};
        for (String[] c : cases) {
            String text = service.create(unknownLineStop("WARNING"), c[0]).text();
            assertThat(text).as(c[0]).startsWith(c[1]).endsWith(c[2]).doesNotContain(c[3], c[4]);
        }
    }

    @Test
    void 판단_불가인데_CRITICAL이_유지되면_직전_판정_유지를_말한다() {
        String[][] held = {
                {"ko", "직전 판정을 유지합니다."},
                {"en", "The previous judgment is kept."},
                {"ja", "直前の判定を維持します。"},
                {"zh-CN", "维持上一次判定。"},
                {"vi", "Giữ nguyên đánh giá trước đó."}};
        for (String[] h : held) {
            assertThat(service.create(unknownLineStop("CRITICAL"), h[0]).text()).as(h[0]).contains(h[1]);
            assertThat(service.create(unknownLineStop("WARNING"), h[0]).text()).as(h[0]).doesNotContain(h[1]);
        }
        assertThat(service.create(unknownLineStop("CRITICAL"), "ko").text()).isEqualTo(
                "위험. 메인 라인 정지 위험 확인이 필요합니다. 대상 BF. 직전 판정을 유지합니다. "
                        + "현재 자료로 판단할 수 없습니다. 관리자 확인이 필요합니다. BF와 차체 AGV의 상태와 통신을 확인하세요.");
    }

    @Test
    void 판단_불가가_아니면_정지_권고_문구는_그대로다() {
        AlertResponse cannotClear = new AlertResponse(13L, "LINE_STOP_RISK", "CRITICAL", "OPEN", "BF", "ZONE", null,
                "CANNOT_CLEAR", null, List.of(), List.of(), OffsetDateTime.parse("2026-11-20T18:00:06+09:00"), null,
                null, null, null, null);

        assertThat(service.create(cannotClear, "ko").text()).isEqualTo(
                "위험. 메인 라인 정지 권고입니다. 대상 BF. BF를 비울 수 없습니다. "
                        + "BF와 차체 AGV를 확인하고 작업자 HMI에서 정지 여부를 판단하세요.");
    }
}
