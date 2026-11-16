package com.sfaas3.team3.tracking.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Docker 없는 PC에서는 건너뛰고, CI에서는 Docker가 없어도 건너뛰지 않는다(실패로 드러남) (decision D-048). */
class DockerOrCiConditionTest {

    @Test
    void Docker가_있으면_돈다() {
        assertThat(DockerOrCiCondition.decide(true, null).isDisabled()).isFalse();
    }

    @Test
    void Docker가_없는_PC에서는_건너뛴다() {
        assertThat(DockerOrCiCondition.decide(false, null).isDisabled()).isTrue();
        assertThat(DockerOrCiCondition.decide(false, "false").isDisabled()).isTrue();
        assertThat(DockerOrCiCondition.decide(false, "").isDisabled()).isTrue();
    }

    @Test
    void CI에서는_Docker가_없어도_건너뛰지_않는다() {
        // GitHub Actions는 CI=true를 넣는다. 돌다가 컨테이너를 못 띄우면 실패하므로 "CI 통과 = 실제로 돌았다"
        assertThat(DockerOrCiCondition.decide(false, "true").isDisabled()).isFalse();
    }
}
