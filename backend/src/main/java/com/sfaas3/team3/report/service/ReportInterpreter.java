package com.sfaas3.team3.report.service;

/**
 * 보고서 해석 문장을 만드는 외부 모델 (AGENTS.md §5: 외부 연결은 인터페이스 뒤에). 운영은 Ollama, 테스트는 가짜.
 * 실패하면 {@link ReportInterpreterException}을 던진다. 고정 문장으로 대신하지 않는다.
 */
public interface ReportInterpreter {

    /**
     * @param labels 응답 문장에 붙일 두 제목(보고서 종류마다 다르다)
     * @return 모델이 실제로 만든 문장과 모델 이름
     */
    Interpretation interpret(String prompt, Labels labels);

    /** 제목을 정하지 않으면 관제 근무 정리의 기본 제목 */
    default Interpretation interpret(String prompt) {
        return interpret(prompt, Labels.DEFAULT);
    }

    record Interpretation(String model, String text) {
    }

    /**
     * 응답 문장의 두 제목. 모델이 쓴 두 부분(meaning, checks)을 "meaning 제목:\n…\n\nchecks 제목:\n- …"로 엮는다.
     *
     * @param meaning 해석 문장의 제목 (예: 운영상 의미, 병목 해석)
     * @param checks  확인 항목의 제목 (예: 다음 확인 항목)
     */
    record Labels(String meaning, String checks) {
        public static final Labels DEFAULT = new Labels("운영상 의미", "다음 확인 항목");
    }
}
