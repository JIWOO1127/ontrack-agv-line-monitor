package com.sfaas3.team3.localization.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.sfaas3.team3.common.exception.RequestValidationException;
import com.sfaas3.team3.common.ollama.OllamaChatClient;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 화면 문구 번역 묶음 (T3-70, docs/api/ui-translations.md). 내부망 Ollama로 번역 카탈로그를 만들고 보강한다.
 * 원문은 앱에 들어 있는 고정 문구뿐이다: 예전 영어 문구(ui-labels.txt, 키 = 영어 문구)와 번역 키 카탈로그
 * (ui-catalog.json, 키 → 영어 기본 문구). 응답은 키·빈 값·길이·제어 문자·자리표시자를 검증하고 하나라도 틀리면
 * 그 묶음을 버린다. 통과한 묶음만 언어·카탈로그 버전·묶음 번호별로 메모리에 캐시한다.
 */
@Service
public class UiTranslationService {
    private static final Logger log = LoggerFactory.getLogger(UiTranslationService.class);
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-z_][a-z0-9_]*)\\}");
    private static final int BATCH_SIZE = 40;
    private static final Map<String, String> LANGUAGES = Map.of(
            "en", "English", "ja", "Japanese", "zh-CN", "Simplified Chinese", "vi", "Vietnamese");
    // Keep these English keys aligned with the fallback labels in the Vue components.
    private static final List<String> LABELS = List.of(
            "Settings", "Display language", "Loading translations…", "Translations unavailable. Using English labels.",
            "Retry", "Narration is available in Korean and English.",
            "Navigation", "Control", "Plans", "History", "Admin", "Log out",
            "Body number (e.g. 0003)", "Search by body number", "Live", "Demo feed", "Connecting", "Live feed off",
            "Disconnected", "Demo", "Example data without a server (VITE_API_MODE=fake)",
            "Line", "Running", "Stopped", "Blocked", "Unknown", "Units shipped in the past hour / hourly production target",
            "Last AGV update (delayed at 5 s, lost at 10 s)", "Equipment",
            "Equipment reports state changes. The count shows devices offline.", "OK",
            "Recommendations and alerts", "Recommendations", "Stop recommendations", "No recommendations",
            "Stop equipment from the operator HMI", "Alerts", "No active alerts", "Unacknowledged",
            "Warning", "Critical", "Info", "Open", "Acknowledged", "Cleared", "Line blocked", "Equipment fault",
            "Inverter trip", "Communication lost", "Suggested check", "Cause", "Suggested action",
            "Acknowledgment required", "Sending…", "Acknowledge", "Could not acknowledge", "Unknown error",
            "Alert audio settings", "Sound", "Narration", "Alert sound could not be enabled.");
    private static final List<Batch> BATCHES = batches();
    /** 원문 전체의 지문. 카탈로그가 바뀌면 캐시 키와 응답의 catalog_version이 바뀐다 */
    public static final String CATALOG_VERSION = version(BATCHES);

    private static List<Batch> batches() {
        List<Batch> batches = new ArrayList<>();
        batches.add(batch(LABELS.stream().map(label -> Map.entry(label, label)).toList()));
        try (var input = UiTranslationService.class.getResourceAsStream("/ui-labels.txt")) {
            if (input != null) {
                var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
                addBatches(batches, reader.lines().filter(label -> !label.isBlank() && !LABELS.contains(label))
                        .distinct().map(label -> Map.entry(label, label)).toList());
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not load UI labels", e);
        }
        try (var input = UiTranslationService.class.getResourceAsStream("/ui-catalog.json")) {
            if (input != null) {
                List<Map.Entry<String, String>> entries = new ArrayList<>();
                for (var entry : JsonMapper.builder().build().readTree(input).properties()) {
                    entries.add(Map.entry(entry.getKey(), entry.getValue().asString()));
                }
                addBatches(batches, entries);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not load UI catalog", e);
        }
        return List.copyOf(batches);
    }

    private static void addBatches(List<Batch> batches, List<Map.Entry<String, String>> entries) {
        for (int start = 0; start < entries.size(); start += BATCH_SIZE) {
            batches.add(batch(entries.subList(start, Math.min(start + BATCH_SIZE, entries.size()))));
        }
    }

    /** entries: 화면 키 → 영어 원문. 모델에는 키 대신 m1, m2 … 를 보내 키가 바뀌지 않게 한다 */
    private static Batch batch(List<Map.Entry<String, String>> entries) {
        Map<String, Entry> source = new LinkedHashMap<>();
        Map<String, String> prompt = new LinkedHashMap<>();
        Map<String, Object> properties = new LinkedHashMap<>();
        for (int index = 0; index < entries.size(); index++) {
            String id = "m" + (index + 1);
            source.put(id, new Entry(entries.get(index).getKey(), entries.get(index).getValue()));
            prompt.put(id, entries.get(index).getValue());
            properties.put(id, Map.of("type", "string"));
        }
        var schema = Map.of("type", "object", "properties", properties, "required", List.copyOf(source.keySet()),
                "additionalProperties", false);
        return new Batch(Map.copyOf(source), schema, JsonMapper.builder().build().writeValueAsString(prompt));
    }

    private static String version(List<Batch> batches) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (Batch batch : batches) {
                for (int index = 1; index <= batch.source().size(); index++) {
                    Entry entry = batch.source().get("m" + index);
                    digest.update((entry.key() + '\0' + entry.english() + '\0').getBytes(StandardCharsets.UTF_8));
                }
            }
            return HexFormat.of().formatHex(digest.digest()).substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private final OllamaChatClient ollama;
    private final Map<BatchKey, Translation> cache = new ConcurrentHashMap<>();
    private final Semaphore available = new Semaphore(1);

    public UiTranslationService(OllamaChatClient ollama) {
        this.ollama = ollama;
    }

    public Translation get(String language) {
        return get(language, 0);
    }

    public Translation get(String language, int part) {
        String target = LANGUAGES.get(language);
        if (target == null) {
            throw new RequestValidationException("language", "지원하는 번역 언어는 en, ja, zh-CN, vi입니다.");
        }
        if (part < 0 || part >= BATCHES.size()) {
            throw new RequestValidationException("part", "번역 문구 묶음 번호가 범위를 벗어났습니다.");
        }
        BatchKey key = new BatchKey(language, CATALOG_VERSION, part);
        Batch batch = BATCHES.get(part);
        Translation cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        // 실패·바쁨 응답에도 다음 묶음 번호를 넣는다. 화면은 실패한 묶음만 건너뛰고 나머지를 이어 받는다
        Integer next = part + 1 < BATCHES.size() ? part + 1 : null;
        Translation fallback = new Translation(language, "fallback", Map.of(), next);
        if (!available.tryAcquire()) {
            // 다른 묶음을 번역 중이다. 화면은 잠시 뒤 같은 묶음을 다시 요청한다
            return new Translation(language, "busy", Map.of(), next);
        }
        try {
            // Recheck after acquiring because a request may have completed in the meantime.
            cached = cache.get(key);
            if (cached != null) {
                return cached;
            }
            String prompt = "Translate the values of this JSON object into " + target
                    + " for an industrial control dashboard. Use short, clear UI terms. Do not change any JSON key. "
                    + "Translate every value. Keep placeholders such as {agv_id} or {seconds} exactly as written. "
                    + "Do not change numbers, codes, IDs, acronyms or product names. "
                    + "Return only a single flat JSON object with every key and no explanation.\n"
                    + batch.json();
            Optional<Translation> generated = ollama.chat(prompt, batch.schema(), 3072, Duration.ofSeconds(45))
                    .flatMap(response -> validatedMessages(response, batch.source(), language, part))
                    .map(messages -> new Translation(language, "ollama", messages, next));
            generated.ifPresent(value -> cache.put(key, value));
            return generated.orElse(fallback);
        } finally {
            available.release();
        }
    }

    private static Optional<Map<String, String>> validatedMessages(JsonNode response, Map<String, Entry> source,
                                                                    String language, int part) {
        String problem = problem(response, source);
        if (problem != null) {
            log.warn("Ollama 번역 묶음 폐기: language={}, part={}, reason={}", language, part, problem);
            return Optional.empty();
        }
        Map<String, String> messages = new LinkedHashMap<>();
        source.forEach((id, entry) -> messages.put(entry.key(), response.path(id).asString().strip()));
        return Optional.of(Map.copyOf(messages));
    }

    /** 응답을 쓸 수 없는 이유(로그용 짧은 코드). 원문·번역 내용은 넣지 않는다. 쓸 수 있으면 null */
    static String problem(JsonNode response, Map<String, Entry> source) {
        if (response == null || !response.isObject()) {
            return "not_object";
        }
        for (String name : response.propertyNames()) {
            if (!source.containsKey(name)) {
                return "extra_key";
            }
        }
        for (var item : source.entrySet()) {
            JsonNode value = response.get(item.getKey());
            if (value == null) {
                return "missing_key";
            }
            String translated = value.isString() ? value.asString().strip() : "";
            String english = item.getValue().english();
            if (translated.isEmpty()) {
                return "empty";
            }
            if (translated.length() > Math.max(240, english.length() * 3)) {
                return "too_long";
            }
            if (translated.codePoints().anyMatch(Character::isISOControl)) {
                return "control_character";
            }
            if (!placeholders(translated).equals(placeholders(english))) {
                return "placeholder";
            }
        }
        return null;
    }

    private static List<String> placeholders(String text) {
        return PLACEHOLDER.matcher(text).results().map(match -> match.group(1)).sorted().toList();
    }

    /** 화면 키와 영어 원문 */
    record Entry(String key, String english) {
    }

    private record Batch(Map<String, Entry> source, Map<String, ?> schema, String json) {
    }

    private record BatchKey(String language, String catalogVersion, int part) {
    }

    public record Translation(String language, String source, Map<String, String> messages,
                              @JsonProperty("next_part") Integer nextPart,
                              @JsonProperty("catalog_version") String catalogVersion) {
        public Translation(String language, String source, Map<String, String> messages) {
            this(language, source, messages, null, CATALOG_VERSION);
        }

        public Translation(String language, String source, Map<String, String> messages, Integer nextPart) {
            this(language, source, messages, nextPart, CATALOG_VERSION);
        }
    }
}
