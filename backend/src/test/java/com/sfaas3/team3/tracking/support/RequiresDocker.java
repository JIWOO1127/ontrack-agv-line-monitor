package com.sfaas3.team3.tracking.support;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Testcontainers 테스트에 붙인다. Docker 없는 PC에서는 건너뛰고, CI에서는 항상 돈다 (DockerOrCiCondition).
 * {@code @Testcontainers}(컨테이너 시작·정지)와 함께 쓴다.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@ExtendWith(DockerOrCiCondition.class)
public @interface RequiresDocker {
}
