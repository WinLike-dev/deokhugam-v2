package com.sprint.deokhugam.support;

import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.elasticsearch.ElasticsearchContainer;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.utility.DockerImageName;

// analysis-nori가 설치된 ES 8.17.4 컨테이너. ES 테스트만 이 설정을 개별로 가져간다
@TestConfiguration(proxyBeanMethods = false)
public class ElasticsearchTestcontainersConfig {

  private static final ImageFromDockerfile IMAGE =
      new ImageFromDockerfile("deokhugam-es-nori:8.17.4", false)
          .withDockerfile(Path.of("docker/elasticsearch/Dockerfile"));

  private static final ElasticsearchContainer ELASTICSEARCH =
      new ElasticsearchContainer(
          DockerImageName.parse(IMAGE.get())
              .asCompatibleSubstituteFor("docker.elastic.co/elasticsearch/elasticsearch")) {
        // Spring TestContext 캐시 축출 시 SmartLifecycle이 공유 컨테이너를 끄지 않게 막는다 (종료 시 Ryuk 정리)
        @Override
        public void stop() {}
      }.withEnv("xpack.security.enabled", "false")
          .withEnv("ES_JAVA_OPTS", "-Xms256m -Xmx256m")
          // CI 러너 디스크 사용률이 높아도 샤드 배치가 막히지 않게 한다
          .withEnv("cluster.routing.allocation.disk.threshold_enabled", "false")
          .withStartupTimeout(Duration.ofMinutes(3));

  static {
    ELASTICSEARCH.start();
  }

  // 컨텍스트가 닫혀도 공유 컨테이너를 멈추지 않도록 destroyMethod를 비운다
  @Bean(destroyMethod = "")
  @ServiceConnection
  public ElasticsearchContainer elasticsearchContainer() {
    return ELASTICSEARCH;
  }
}
