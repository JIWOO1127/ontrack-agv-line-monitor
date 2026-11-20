package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.service.SpeechProcessRunner.EngineMissingException;
import com.sfaas3.team3.alert.service.SpeechProcessRunner.Outcome;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 안내 문구를 eSpeak NG로 WAV로 만든다. 언어 allowlist, 1,000자 제한, 실행 시간 3초, 동시 실행 2개.
 * 만들 수 없으면 빈 값(API는 204)이고 실패 종류를 서버 로그에 남긴다. 문구 내용은 기록하지 않는다.
 */
@Service
public class AlertSpeechService {
    private static final Logger log = LoggerFactory.getLogger(AlertSpeechService.class);
    // ja는 넣지 않는다: eSpeak NG ja 음성은 가나만 읽고 한자를 "Chinese letter"로 읽는다(11/19 WAV·IPA 확인).
    // 경보 안내 일본어 문구는 대부분 한자라 알아들을 수 없다. 일본어 화면은 낭독 없이 문구만 보인다
    private static final Map<String, String> VOICES =
            Map.of("ko", "ko", "en", "en-us", "zh-CN", "cmn", "vi", "vi");
    static final int MAX_TEXT_LENGTH = 1000;
    static final int MAX_CONCURRENT = 2;
    static final Duration TIMEOUT = Duration.ofSeconds(3);
    private static final int WAV_HEADER_BYTES = 44;

    private final Semaphore available = new Semaphore(MAX_CONCURRENT);
    private final String executable;
    private final SpeechProcessRunner runner;

    public AlertSpeechService(@Value("${ontrack.alert.speech-executable:espeak-ng}") String executable,
                              SpeechProcessRunner runner) {
        this.executable = executable;
        this.runner = runner;
    }

    public Optional<byte[]> synthesize(String language, String text) {
        String voice = VOICES.get(language);
        if (voice == null || text == null || text.isBlank() || text.length() > MAX_TEXT_LENGTH) {
            return Optional.empty();
        }
        if (!available.tryAcquire()) {
            log.warn("음성 합성 동시 실행 제한({}개)으로 건너뜁니다: voice={}", MAX_CONCURRENT, voice);
            return Optional.empty();
        }
        Path wav = null;
        try {
            wav = Files.createTempFile("ontrack-alert-", ".wav");
            Outcome outcome = runner.run(List.of(executable, "-b", "1", "-v", voice, "-w", wav.toString(), "--stdin"),
                    text.getBytes(StandardCharsets.UTF_8), TIMEOUT);
            if (!outcome.finished()) {
                log.warn("음성 합성 시간 초과({}초): voice={}", TIMEOUT.toSeconds(), voice);
                return Optional.empty();
            }
            if (outcome.exitCode() != 0) {
                log.warn("음성 합성 엔진 비정상 종료: exit={}, voice={}", outcome.exitCode(), voice);
                return Optional.empty();
            }
            if (Files.size(wav) <= WAV_HEADER_BYTES) {
                log.warn("WAV 생성 실패: 소리 없는 파일, voice={}", voice);
                return Optional.empty();
            }
            return Optional.of(Files.readAllBytes(wav));
        } catch (EngineMissingException e) {
            log.warn("음성 합성 실행 파일을 시작할 수 없습니다: executable={}", executable);
            return Optional.empty();
        } catch (IOException e) {
            log.warn("WAV 생성 실패: {}, voice={}", e.getClass().getSimpleName(), voice);
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("음성 합성이 중단되었습니다: voice={}", voice);
            return Optional.empty();
        } finally {
            try {
                if (wav != null) {
                    Files.deleteIfExists(wav);
                }
            } catch (IOException ignored) {
                // 임시 파일을 지우지 못해도 만든 음성은 유효하다.
            } finally {
                available.release();
            }
        }
    }
}
