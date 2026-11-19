package com.sfaas3.team3.report.service;

/**
 * 보고서 해석 문장을 만드는 외부 모델 (AGENTS.md §5: 외부 연결은 인터페이스 뒤에). 운영은 Ollama, 테스트는 가짜.
 * 실패하면 {@link ReportInterpreterException}을 던진다. 고정 문장으로 대신하지 않는다.
 */
public interface ReportInterpreter {

    /** @return 모델이 실제로 만든 문장과 모델 이름 */
    Interpretation interpret(String prompt);

    record Interpretation(String model, String text) {
    }
}
