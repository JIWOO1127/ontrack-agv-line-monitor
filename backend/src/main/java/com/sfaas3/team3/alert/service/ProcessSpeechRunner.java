package com.sfaas3.team3.alert.service;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/** 실제 OS 프로세스로 음성 합성 엔진을 실행한다. 표준 출력·오류는 버린다. */
@Component
public class ProcessSpeechRunner implements SpeechProcessRunner {

    @Override
    public Outcome run(List<String> command, byte[] stdin, Duration timeout) throws IOException, InterruptedException {
        Process process;
        try {
            process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException e) {
            throw new EngineMissingException(e);
        }
        try {
            try (var input = process.getOutputStream()) {
                input.write(stdin);
            }
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                return new Outcome(false, -1);
            }
            return new Outcome(true, process.exitValue());
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }
}
