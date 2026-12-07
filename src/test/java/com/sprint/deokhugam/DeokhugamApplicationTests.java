package com.sprint.deokhugam;

import static org.assertj.core.api.Assertions.assertThat;

import com.sprint.deokhugam.common.outbox.OutboxPollingRelay;
import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
class DeokhugamApplicationTests {

  @Autowired ApplicationContext context;

  @Test
  void contextLoadsInProcessByDefault() {
    assertThat(context.getEnvironment().getProperty("app.events.delivery-mode"))
        .isEqualTo("in-process");
    assertThat(context.getBeansOfType(OutboxPollingRelay.class)).isEmpty();
    assertThat(context.containsBean("reviewEventsTopic")).isFalse();
    assertThat(context.containsBean("kafkaContainer")).isFalse();
  }
}
