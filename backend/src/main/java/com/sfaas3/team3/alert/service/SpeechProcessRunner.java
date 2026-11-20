package com.sfaas3.team3.alert.service;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

/**
 * 음성 합성 프로세스(eSpeak NG) 실행 경계. 테스트에서는 실제 프로세스 대신 가짜 구현을 넣는다.
 */
public interface SpeechProcessRunner {

    /**
     * 명령을 실행하고 stdin을 쓴 뒤 timeout까지 기다린다. 시간이 지나면 프로세스를 끝내고 finished=false.
     *
     * @throws EngineMissingException 실행 파일을 시작할 수 없을 때(설치되지 않음 등)
     * @throws IOException            stdin 쓰기 등 그 밖의 입출력 실패
     */
    Outcome run(List<String> command, byte[] stdin, Duration timeout) throws IOException, InterruptedException;

    record Outcome(boolean finished, int exitCode) {
    }

    /** 합성 엔진 실행 파일을 시작하지 못함 */
    final class EngineMissingException extends IOException {
        public EngineMissingException(IOException cause) {
            super(cause.getMessage(), cause);
        }
    }
}
