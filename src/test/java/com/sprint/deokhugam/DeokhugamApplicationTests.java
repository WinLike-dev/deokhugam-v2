package com.sprint.deokhugam;

import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
class DeokhugamApplicationTests {

  @Test
  void contextLoads() {}
}
