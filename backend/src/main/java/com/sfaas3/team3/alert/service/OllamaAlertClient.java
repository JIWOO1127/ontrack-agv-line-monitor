package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.common.ollama.OllamaChatClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import org.springframework.stereotype.Component;

@Component
public class OllamaAlertClient {

    private static final Map<String, ?> SCHEMA = Map.of("type", "object", "required", List.of("text"),
            "properties", Map.of("text", Map.of("type", "string")));

    private final OllamaChatClient ollama;
    private final Semaphore available = new Semaphore(1);

    public OllamaAlertClient(OllamaChatClient ollama) {
        this.ollama = ollama;
    }

    Optional<String> opening(String language, String example) {
        if (!available.tryAcquire()) {
            return Optional.empty();
        }
        try {
            String languageName = switch (language) {
                case "ko" -> "Korean";
                case "ja" -> "Japanese";
                case "zh-CN" -> "Simplified Chinese";
                case "vi" -> "Vietnamese";
                default -> "English";
            };
            String prompt = "Write one short " + languageName
                    + " sentence announcing lost communication with the literal placeholder {agv}. "
                    + "Preserve the placeholder. State only that communication was lost. Example: " + example;
            return ollama.chat(prompt, SCHEMA, 80, Duration.ofSeconds(5))
                    .map(response -> response.path("text").asString("").strip()).filter(text -> !text.isEmpty());
        } finally {
            available.release();
        }
    }
}
