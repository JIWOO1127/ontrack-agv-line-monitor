package com.sfaas3.team3.localization.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.sfaas3.team3.common.exception.RequestValidationException;
import com.sfaas3.team3.common.ollama.OllamaChatClient;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@ExtendWith(OutputCaptureExtension.class)
class UiTranslationServiceTest {
    private final OllamaChatClient ollama = mock(OllamaChatClient.class);
    private final UiTranslationService service = new UiTranslationService(ollama);
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void translatesFixedUiLabelsAndCachesEachLanguage() {
        validTranslations();

        var japanese = service.get("ja");
        assertThat(japanese.language()).isEqualTo("ja");
        assertThat(japanese.source()).isEqualTo("ollama");
        assertThat(japanese.messages()).containsEntry("Settings", "設定").containsKey("Display language");
        assertThat(service.get("ja")).isSameAs(japanese);
        assertThat(service.get("vi").language()).isEqualTo("vi");
        verify(ollama, times(2)).chat(anyString(), anyMap(), anyInt(), any());
    }

    @Test
    void rejectsIncompleteMapsAndRetriesAfterFallback() {
        when(ollama.chat(anyString(), anyMap(), anyInt(), any())).thenReturn(Optional.of(json.createObjectNode()));
        assertThat(service.get("zh-CN").source()).isEqualTo("fallback");
        assertThat(service.get("zh-CN").messages()).isEmpty();

        validTranslations();
        assertThat(service.get("zh-CN").source()).isEqualTo("ollama");
    }

    @Test
    void fallsBackWhenOllamaIsUnavailable() {
        when(ollama.chat(anyString(), anyMap(), anyInt(), any())).thenReturn(Optional.empty());
        assertThat(service.get("en")).isEqualTo(new UiTranslationService.Translation("en", "fallback", Map.of(), 1));
    }

    @Test
    void fallbackStillPointsToTheNextBatchSoTheBrowserCanContinue() {
        int last = lastPart();
        when(ollama.chat(anyString(), anyMap(), anyInt(), any())).thenReturn(Optional.of(json.createObjectNode()));

        var invalid = service.get("vi", 0);
        assertThat(invalid.source()).isEqualTo("fallback");
        assertThat(invalid.nextPart()).isEqualTo(1);
        assertThat(json.readTree(json.writeValueAsString(invalid)).path("next_part").asInt()).isEqualTo(1);
        assertThat(service.get("vi", last).nextPart()).isNull();
    }

    @Test
    void rejectsUnsupportedLanguagesBeforeCallingOllama() {
        assertThatThrownBy(() -> service.get("xx")).isInstanceOf(RequestValidationException.class);
        verifyNoInteractions(ollama);
    }

    @Test
    void servesTheNextStaticLabelBatchAndRejectsAnOutOfRangePart() {
        validTranslations();
        assertThat(service.get("ja").nextPart()).isEqualTo(1);
        var response = json.readTree(json.writeValueAsString(service.get("ja")));
        assertThat(response.path("next_part").asInt()).isEqualTo(1);
        var next = service.get("ja", 1);
        assertThat(next.messages()).isNotEmpty().doesNotContainKey("Settings");
        assertThat(service.get("ja", 1)).isSameAs(next);
        assertThatThrownBy(() -> service.get("ja", 1000)).isInstanceOf(RequestValidationException.class);
    }

    @Test
    void translatesTheKeyCatalogAndKeepsPlaceholders() {
        int part = catalogPart("alert.note.CELL_FULL");
        echoTranslations(" [ja]");
        var batch = service.get("ja", part);
        assertThat(batch.source()).isEqualTo("ollama");
        assertThat(batch.catalogVersion()).isEqualTo(UiTranslationService.CATALOG_VERSION).hasSize(12);
        assertThat(batch.messages()).containsEntry("alert.note.CELL_FULL",
                "Destination cell {cell_id} for {body_no} at the front of BF is busy, {seconds} s remaining{faults} [ja]");
        var response = json.readTree(json.writeValueAsString(batch));
        assertThat(response.path("catalog_version").asString()).isEqualTo(UiTranslationService.CATALOG_VERSION);
    }

    @Test
    void discardsBatchesWithMissingOrExtraKeysEmptyValuesOrLostPlaceholders(CapturedOutput output) {
        int part = catalogPart("alert.note.CELL_FULL");
        record Case(String reason, java.util.function.Consumer<ObjectNode> breakIt) {
        }
        List<Case> cases = List.of(
                new Case("extra_key", node -> node.put("m999", "x")),
                new Case("missing_key", node -> node.remove("m1")),
                new Case("empty", node -> node.put("m1", " ")),
                new Case("placeholder", node -> node.properties().forEach(
                        entry -> node.put(entry.getKey(), entry.getValue().asString().replace("{", "(")))),
                new Case("control_character", node -> node.put("m1", "a\u0007b")),
                new Case("too_long", node -> node.put("m1", "x".repeat(2000))));
        for (Case c : cases) {
            when(ollama.chat(anyString(), anyMap(), anyInt(), any())).thenAnswer(call -> {
                ObjectNode node = (ObjectNode) echo(call.getArgument(0), "");
                c.breakIt().accept(node);
                return Optional.of(node);
            });
            var result = service.get("vi", part);
            assertThat(result.source()).as(c.reason()).isEqualTo("fallback");
            assertThat(result.messages()).as(c.reason()).isEmpty();
            assertThat(output).contains("reason=" + c.reason());
        }
        when(ollama.chat(anyString(), anyMap(), anyInt(), any())).thenReturn(Optional.of(json.createArrayNode()));
        assertThat(service.get("vi", part).source()).isEqualTo("fallback");
        assertThat(output).contains("reason=not_object").doesNotContain("Destination cell");
    }

    @Test
    void cachesEachLanguageAndBatchSeparately() {
        echoTranslations(" *");
        service.get("ja", 0);
        service.get("ja", 0);
        service.get("ja", 1);
        service.get("vi", 0);
        verify(ollama, times(3)).chat(anyString(), anyMap(), anyInt(), any());
        assertThat(service.get("vi", 0)).isNotSameAs(service.get("ja", 0));
    }

    @Test
    void answersBusyWithTheNextBatchWhileAnotherBatchIsBeingTranslated() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(ollama.chat(anyString(), anyMap(), anyInt(), any())).thenAnswer(call -> {
            started.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return Optional.of(echo(call.getArgument(0), " *"));
        });
        CompletableFuture<UiTranslationService.Translation> first = CompletableFuture.supplyAsync(() -> service.get("ja"));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        // 바쁨은 실패가 아니다: 화면이 잠시 뒤 같은 묶음을 다시 요청하고, 그래도 다음 묶음 번호를 안다
        var busy = service.get("vi");
        assertThat(busy.source()).isEqualTo("busy");
        assertThat(busy.messages()).isEmpty();
        assertThat(busy.nextPart()).isEqualTo(1);
        assertThat(service.get("ja").source()).isEqualTo("busy");

        release.countDown();
        assertThat(first.get(5, TimeUnit.SECONDS).source()).isEqualTo("ollama");
        assertThat(service.get("ja").source()).isEqualTo("ollama");
    }

    /** 모델이 원문 뒤에 suffix를 붙여 돌려준다고 본다(자리표시자 유지) */
    private void echoTranslations(String suffix) {
        when(ollama.chat(anyString(), anyMap(), anyInt(), any()))
                .thenAnswer(call -> Optional.of(echo(call.getArgument(0), suffix)));
    }

    private JsonNode echo(String prompt, String suffix) {
        JsonNode source = json.readTree(prompt.substring(prompt.indexOf('\n') + 1));
        ObjectNode response = json.createObjectNode();
        source.properties().forEach(entry -> response.put(entry.getKey(), entry.getValue().asString() + suffix));
        return response;
    }

    /** 마지막 묶음 번호 */
    private int lastPart() {
        echoTranslations("");
        var probe = new UiTranslationService(ollama);
        int part = 0;
        while (probe.get("en", part).nextPart() != null) {
            part++;
        }
        return part;
    }

    /** 그 키가 들어 있는 묶음 번호 */
    private int catalogPart(String key) {
        echoTranslations("");
        for (int part = 0; ; part++) {
            if (new UiTranslationService(ollama).get("en", part).messages().containsKey(key)) {
                return part;
            }
        }
    }

    private void validTranslations() {
        when(ollama.chat(anyString(), anyMap(), anyInt(), any())).thenAnswer(call -> {
            Map<?, ?> schema = call.getArgument(1);
            List<?> ids = (List<?>) schema.get("required");
            ObjectNode response = json.createObjectNode();
            ids.forEach(id -> response.put(id.toString(), "設定"));
            return Optional.of(response);
        });
    }
}
