package com.sprint.deokhugam.support;

import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "app.events", name = "delivery-mode", havingValue = "outbox-kafka")
public class KafkaTestcontainersConfig {

  @Bean(destroyMethod = "")
  @ServiceConnection
  public KafkaContainer kafkaContainer() {
    return new KafkaContainer(DockerImageName.parse("apache/kafka:3.9.0"))
        // Kafka 3.9.0은 컨트롤러 리스너의 0.0.0.0 바인딩을 거부한다(KAFKA-18281).
        .withEnv("KAFKA_LISTENERS", "PLAINTEXT://:9092,BROKER://:9093,CONTROLLER://localhost:9094")
        .waitingFor(
            Wait.forSuccessfulCommand(
                    "/opt/kafka/bin/kafka-broker-api-versions.sh --bootstrap-server localhost:9093")
                .withStartupTimeout(Duration.ofMinutes(2)));
  }
}
