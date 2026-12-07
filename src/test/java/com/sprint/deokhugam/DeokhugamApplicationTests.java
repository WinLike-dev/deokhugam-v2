package com.sprint.deokhugam;

import com.sprint.deokhugam.support.PostgresTestcontainersConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
@Import(PostgresTestcontainersConfig.class)
class DeokhugamApplicationTests {

  @Test
  void contextLoads() {}
}
