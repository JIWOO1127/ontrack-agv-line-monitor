package com.sfaas3.team3.alert.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.alert.service.SpeechProcessRunner.EngineMissingException;
import com.sfaas3.team3.alert.service.SpeechProcessRunner.Outcome;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** 실제 eSpeak 프로세스를 띄우지 않고 실행 경계(SpeechProcessRunner)를 가짜로 바꿔 시험한다. */
@ExtendWith(OutputCaptureExtension.class)
class AlertSpeechServiceTest {

    private static final byte[] WAV = new byte[128];

    private final List<List<String>> commands = new ArrayList<>();
    private final List<String> inputs = new ArrayList<>();

    /** -w 경로에 bytes를 쓰고 outcome을 돌려주는 가짜 엔진 */
    private SpeechProcessRunner engine(byte[] bytes, Outcome outcome) {
        return (command, stdin, timeout) -> {
            commands.add(command);
            inputs.add(new String(stdin, StandardCharsets.UTF_8));
            assertThat(timeout).isEqualTo(Duration.ofSeconds(3));
            Files.write(Path.of(command.get(command.indexOf("-w") + 1)), bytes);
            return outcome;
        };
    }

    @Test
    void 언어별_음성을_골라_WAV를_돌려준다() {
        var speech = new AlertSpeechService("espeak-ng", engine(WAV, new Outcome(true, 0)));
        for (String language : List.of("ko", "en", "zh-CN", "vi")) {
            assertThat(speech.synthesize(language, "Cảnh báo. AGV-B01")).contains(WAV);
        }
        assertThat(commands).extracting(command -> command.get(command.indexOf("-v") + 1))
                .containsExactly("ko", "en-us", "cmn", "vi");
        assertThat(commands.getFirst()).startsWith("espeak-ng").endsWith("--stdin");
        assertThat(inputs).allMatch("Cảnh báo. AGV-B01"::equals);
    }

    @Test
    void 지원하지_않는_언어_빈_문구_1000자_초과는_엔진을_부르지_않는다() {
        var speech = new AlertSpeechService("espeak-ng", engine(WAV, new Outcome(true, 0)));
        assertThat(speech.synthesize("fr", "hello")).isEmpty();
        // eSpeak NG ja는 한자를 "Chinese letter"로 읽어(11/19 WAV·IPA 확인) 일본어 낭독을 하지 않는다
        assertThat(speech.synthesize("ja", "設備故障")).isEmpty();
        assertThat(speech.synthesize("en", " ")).isEmpty();
        assertThat(speech.synthesize("en", null)).isEmpty();
        assertThat(speech.synthesize("en", "a".repeat(1001))).isEmpty();
        assertThat(speech.synthesize("en", "a".repeat(1000))).isPresent();
        assertThat(commands).hasSize(1);
    }

    @Test
    void 실행_파일이_없으면_빈_값과_로그(CapturedOutput output) {
        var speech = new AlertSpeechService("missing-espeak", (command, stdin, timeout) -> {
            throw new EngineMissingException(new IOException("error=2, No such file or directory"));
        });
        assertThat(speech.synthesize("vi", "Cảnh báo")).isEmpty();
        assertThat(output).contains("음성 합성 실행 파일을 시작할 수 없습니다: executable=missing-espeak")
                .doesNotContain("Cảnh báo");
    }

    @Test
    void 비정상_종료_시간_초과_빈_WAV_입출력_실패를_구분해_기록한다(CapturedOutput output) {
        assertThat(new AlertSpeechService("espeak-ng", engine(WAV, new Outcome(true, 1)))
                .synthesize("en", "text")).isEmpty();
        assertThat(new AlertSpeechService("espeak-ng", engine(WAV, new Outcome(false, -1)))
                .synthesize("en", "text")).isEmpty();
        assertThat(new AlertSpeechService("espeak-ng", engine(new byte[44], new Outcome(true, 0)))
                .synthesize("en", "text")).isEmpty();
        assertThat(new AlertSpeechService("espeak-ng", (command, stdin, timeout) -> {
            throw new IOException("Broken pipe");
        }).synthesize("en", "text")).isEmpty();

        assertThat(output).contains("음성 합성 엔진 비정상 종료: exit=1", "음성 합성 시간 초과(3초)",
                "WAV 생성 실패: 소리 없는 파일", "WAV 생성 실패: IOException");
    }

    @Test
    void 만든_뒤_임시_WAV를_지운다() {
        List<Path> files = new ArrayList<>();
        var speech = new AlertSpeechService("espeak-ng", (command, stdin, timeout) -> {
            Path wav = Path.of(command.get(command.indexOf("-w") + 1));
            files.add(wav);
            Files.write(wav, WAV);
            return new Outcome(true, 0);
        });
        assertThat(speech.synthesize("zh-CN", "警报")).isPresent();
        assertThat(files).singleElement().satisfies(path -> assertThat(path).doesNotExist());
    }

    @Test
    void 동시_실행은_두_개까지(CapturedOutput output) throws Exception {
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        var speech = new AlertSpeechService("espeak-ng", (command, stdin, timeout) -> {
            started.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            Files.write(Path.of(command.get(command.indexOf("-w") + 1)), WAV);
            return new Outcome(true, 0);
        });
        CompletableFuture<Optional<byte[]>> first = CompletableFuture.supplyAsync(() -> speech.synthesize("en", "a"));
        CompletableFuture<Optional<byte[]>> second = CompletableFuture.supplyAsync(() -> speech.synthesize("en", "b"));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        assertThat(speech.synthesize("en", "c")).isEmpty();
        assertThat(output).contains("음성 합성 동시 실행 제한(2개)");

        release.countDown();
        assertThat(first.get(5, TimeUnit.SECONDS)).isPresent();
        assertThat(second.get(5, TimeUnit.SECONDS)).isPresent();
        assertThat(speech.synthesize("en", "d")).isPresent();
    }

    @Test
    void 실제_실행기는_없는_실행_파일을_엔진_없음으로_알린다() {
        var runner = new ProcessSpeechRunner();
        assertThatThrownBy(() -> runner.run(
                        List.of("ontrack-missing-speech-engine-t3-70"), new byte[0], Duration.ofSeconds(1)))
                .isInstanceOf(EngineMissingException.class);
    }
}
