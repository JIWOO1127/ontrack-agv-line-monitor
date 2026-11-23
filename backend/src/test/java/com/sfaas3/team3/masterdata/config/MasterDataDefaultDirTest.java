package com.sfaas3.team3.masterdata.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

/**
 * T3-115: 백엔드를 옵션 없이 띄우면 단방향 순환로 지도(master-data-loop)를 읽는다.
 * 시험 설정(src/test/resources/application.properties)은 기존 시험을 위해 옛 지도로 고정하므로, 여기서는 main 의
 * application.yml 값을 직접 읽어 확인한다.
 */
class MasterDataDefaultDirTest {

    @Test
    void 기본_기준정보_폴더는_단방향_순환로_지도다() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        Properties props = yaml.getObject();

        assertThat(props.getProperty("ontrack.master-data.dir"))
                .isEqualTo("${MASTER_DATA_DIR:../docs/design/master-data-loop}");
    }
}
