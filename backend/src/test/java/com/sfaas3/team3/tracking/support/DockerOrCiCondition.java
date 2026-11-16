package com.sfaas3.team3.tracking.support;

import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.testcontainers.DockerClientFactory;

/**
 * Testcontainers 테스트를 돌릴지 정한다 (decision D-048).
 * - Docker가 있으면 돈다.
 * - Docker가 없는 PC에서는 건너뛴다.
 * - CI(환경 변수 CI=true, GitHub Actions가 넣음)에서는 Docker가 없어도 건너뛰지 않는다.
 *   그러면 컨테이너를 못 띄워 실패하므로, CI가 통과했다는 것이 곧 "실제로 돌았다"는 증거가 된다.
 */
public class DockerOrCiCondition implements ExecutionCondition {

    @Override
    public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
        return decide(DockerClientFactory.instance().isDockerAvailable(), System.getenv("CI"));
    }

    static ConditionEvaluationResult decide(boolean dockerAvailable, String ciEnv) {
        if (dockerAvailable) {
            return ConditionEvaluationResult.enabled("Docker 있음");
        }
        if ("true".equalsIgnoreCase(ciEnv)) {
            return ConditionEvaluationResult.enabled("CI에서는 건너뛰지 않음 (Docker 없음 → 실패로 드러남)");
        }
        return ConditionEvaluationResult.disabled("Docker 없음: Testcontainers 테스트 건너뜀");
    }
}
