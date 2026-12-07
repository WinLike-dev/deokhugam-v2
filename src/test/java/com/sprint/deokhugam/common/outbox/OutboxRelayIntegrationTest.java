package com.sprint.deokhugam.common.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sprint.deokhugam.book.adapter.persistence.BookJpaRepository;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
    properties = {
      "app.events.delivery-mode=outbox-kafka",
      "management.endpoints.web.exposure.include=prometheus"
    })
@AutoConfigureMockMvc
@AutoConfigureMetrics
@MockitoSpyBean(types = KafkaTemplate.class)
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
@Tag("postgres")
class OutboxRelayIntegrationTest {

  @Autowired JdbcTemplate jdbc;
  @Autowired OutboxEventPublisher publisher;
  @Autowired OutboxPollingRelay relay;
  @Autowired OutboxMetrics metrics;
  @Autowired OutboxCleanupScheduler cleanup;
  @Autowired MeterRegistry registry;
  @Autowired MockMvc mvc;
  @Autowired BookJpaRepository books;
  @Autowired PlatformTransactionManager transactionManager;
  @Autowired KafkaConnectionDetails connectionDetails;
  @Autowired KafkaTemplate<String, String> kafka;

  private TransactionTemplate tx;

  @BeforeEach
  void setUp() {
    tx = new TransactionTemplate(transactionManager);
    jdbc.update("delete from outbox_events");
  }

  @AfterEach
  void tearDown() {
    jdbc.update("delete from outbox_events");
  }

  @Test
  @DisplayName("트랜잭션 밖에서는 아웃박스 이벤트를 적재할 수 없다")
  void publishRequiresTransaction() {
    String bookId = UUID.randomUUID().toString();

    assertThatThrownBy(
            () ->
                publisher.publish(
                    EventTopics.BOOK, bookId, "BookCreated", "book", bookId, Map.of()))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThat(countOutbox()).isZero();
  }

  @Test
  @DisplayName("원본 트랜잭션이 롤백되면 아웃박스 행도 남지 않고 Kafka로 발행되지 않는다")
  void rollbackSkipsOutbox() {
    Book book = Book.create("롤백 도서", "저자", "소개", "출판사", LocalDate.of(2026, 1, 1), null, null);
    UUID eventId =
        tx.execute(
            status -> {
              String key = books.saveAndFlush(book).getId().toString();
              UUID id =
                  publisher.publish(EventTopics.BOOK, key, "BookCreated", "book", key, Map.of());
              assertThat(countOutbox()).isEqualTo(1);
              status.setRollbackOnly();
              return id;
            });

    assertThat(books.existsById(book.getId())).isFalse();
    assertThat(countOutbox()).isZero();
    assertThat(relay.relayBatch()).isZero();
    assertThat(readEvents(EventTopics.BOOK, eventId)).isEmpty();
  }

  @Test
  @DisplayName("커밋된 아웃박스를 릴레이가 토픽·헤더·payload와 함께 발행하고 PUBLISHED로 갱신한다")
  void committedEventIsPublished() {
    String partitionKey = UUID.randomUUID().toString();
    double successBefore = counter("success");
    UUID eventId = publishCommitted(EventTopics.REVIEW, partitionKey, "hello");

    assertThat(statusByEventId(eventId)).isEqualTo("PENDING");
    assertThat(relay.relayBatch()).isEqualTo(1);
    assertThat(statusByEventId(eventId)).isEqualTo("PUBLISHED");
    assertThat(isPublished(eventId)).isTrue();

    List<ConsumerRecord<String, String>> records = readEvents(EventTopics.REVIEW, eventId);
    assertThat(records).hasSize(1);
    ConsumerRecord<String, String> record = records.getFirst();
    assertThat(record.key()).isEqualTo(partitionKey);
    assertThat(header(record, OutboxPollingRelay.HEADER_EVENT_ID)).isEqualTo(eventId.toString());
    assertThat(header(record, OutboxPollingRelay.HEADER_EVENT_TYPE)).isEqualTo("ReviewCreated");
    assertThat(header(record, OutboxPollingRelay.HEADER_AGGREGATE_TYPE)).isEqualTo("review");
    assertThat(header(record, OutboxPollingRelay.HEADER_AGGREGATE_ID)).isEqualTo(partitionKey);
    assertThat(record.value())
        .contains("\"eventType\":\"ReviewCreated\"")
        .contains("\"content\":\"hello\"")
        .contains(eventId.toString());

    assertThat(counter("success")).isEqualTo(successBefore + 1);
  }

  @Test
  @DisplayName("선점한 행과 같은 키는 대기하고 다른 키는 동시에 발행된다")
  void concurrentPollingSkipsLockedRows() throws Exception {
    String key = UUID.randomUUID().toString();
    UUID first = publishCommitted(EventTopics.BOOK, key, "first");
    UUID sameKey = publishCommitted(EventTopics.BOOK, key, "same key");
    UUID otherKey = publishCommitted(EventTopics.BOOK, UUID.randomUUID().toString(), "other key");
    CountDownLatch sendEntered = new CountDownLatch(1);
    CountDownLatch allowSend = new CountDownLatch(1);
    doAnswer(
            invocation -> {
              sendEntered.countDown();
              assertThat(allowSend.await(10, TimeUnit.SECONDS)).isTrue();
              return invocation.callRealMethod();
            })
        .when(kafka)
        .send(
            argThat(
                (ProducerRecord<String, String> record) ->
                    record != null
                        && first
                            .toString()
                            .equals(
                                header(
                                    record
                                        .headers()
                                        .lastHeader(OutboxPollingRelay.HEADER_EVENT_ID)))));

    try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
      Future<Integer> firstPoll = pool.submit(() -> relay.relayBatch(1));
      try {
        assertThat(sendEntered.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(relay.relayBatch()).isEqualTo(1);
        assertThat(statusByEventId(first)).isEqualTo("PENDING");
        assertThat(statusByEventId(sameKey)).isEqualTo("PENDING");
        assertThat(statusByEventId(otherKey)).isEqualTo("PUBLISHED");
      } finally {
        allowSend.countDown();
      }
      assertThat(firstPoll.get(10, TimeUnit.SECONDS)).isEqualTo(1);
    }

    assertThat(relay.relayBatch()).isEqualTo(1);
    assertThat(statusByEventId(first)).isEqualTo("PUBLISHED");
    assertThat(statusByEventId(sameKey)).isEqualTo("PUBLISHED");
    assertThat(readEvents(EventTopics.BOOK, first, sameKey))
        .extracting(record -> header(record, OutboxPollingRelay.HEADER_EVENT_ID))
        .containsExactly(first.toString(), sameKey.toString());
    assertThat(readEvents(EventTopics.BOOK, otherKey)).hasSize(1);
  }

  @Test
  @DisplayName("서로 다른 키의 전송을 먼저 요청하고 실패한 키만 재시도한다")
  void pipelinesDifferentKeysBeforeWaitingForResults() {
    String firstKey = UUID.randomUUID().toString();
    String secondKey = UUID.randomUUID().toString();
    UUID first = publishCommitted(EventTopics.REVIEW, firstKey, "first");
    UUID next = publishCommitted(EventTopics.REVIEW, firstKey, "next");
    UUID second = publishCommitted(EventTopics.REVIEW, secondKey, "second");
    var firstSend = new CompletableFuture<SendResult<String, String>>();
    doReturn(firstSend.orTimeout(2, TimeUnit.SECONDS))
        .when(kafka)
        .send(
            argThat(
                (ProducerRecord<String, String> record) ->
                    record != null && firstKey.equals(record.key())));
    doAnswer(
            invocation -> {
              firstSend.completeExceptionally(new IllegalStateException("retry first"));
              return invocation.callRealMethod();
            })
        .when(kafka)
        .send(
            argThat(
                (ProducerRecord<String, String> record) ->
                    record != null && secondKey.equals(record.key())));

    assertThat(relay.relayBatch()).isEqualTo(2);
    assertThat(lastErrorByEventId(first)).contains("retry first");
    assertThat(statusByEventId(next)).isEqualTo("PENDING");
    assertThat(statusByEventId(second)).isEqualTo("PUBLISHED");
    assertThat(relay.relayBatch()).isZero();
  }

  @Test
  @DisplayName("발행 실패는 백오프로 재시도하고 최대 시도에 도달하면 FAILED가 된다")
  void failureBacksOffAndEventuallyDies() {
    double failBefore = counter("fail");
    double deadBefore = counter("dead");
    UUID eventId = publishCommitted("invalid topic!", UUID.randomUUID().toString(), "boom");

    assertRetryDelay(eventId, 1);
    assertThat(statusByEventId(eventId)).isEqualTo("PENDING");
    assertThat(attemptCountByEventId(eventId)).isEqualTo(1);
    assertThat(lastErrorByEventId(eventId)).isNotNull();
    assertThat(counter("fail")).isEqualTo(failBefore + 1);

    makeDue(eventId);
    assertRetryDelay(eventId, 2);
    assertThat(attemptCountByEventId(eventId)).isEqualTo(2);
    assertThat(counter("fail")).isEqualTo(failBefore + 2);

    makeDue(eventId);
    assertThat(relay.relayBatch()).isEqualTo(1);
    assertThat(statusByEventId(eventId)).isEqualTo("FAILED");
    assertThat(attemptCountByEventId(eventId)).isEqualTo(3);
    assertThat(relay.relayBatch()).isZero();
    assertThat(counter("dead")).isEqualTo(deadBefore + 1);
  }

  @Test
  @DisplayName("긴 오류는 PostgreSQL 문자 길이에 맞춰 저장하고 재시도 성공 시 지운다")
  void longErrorIsTruncatedAndClearedOnSuccess() {
    String key = UUID.randomUUID().toString();
    UUID eventId = publishCommitted(EventTopics.STORAGE, key, "retry");
    String supplementaryCharacter = "\uD83D\uDE00";
    doReturn(
            CompletableFuture.failedFuture(
                new IllegalStateException("\0" + supplementaryCharacter.repeat(1_200))))
        .doCallRealMethod()
        .when(kafka)
        .send(
            argThat(
                (ProducerRecord<String, String> record) ->
                    record != null && key.equals(record.key())));

    assertThat(relay.relayBatch()).isEqualTo(1);
    String error = lastErrorByEventId(eventId);
    assertThat(error)
        .startsWith("IllegalStateException: " + supplementaryCharacter)
        .doesNotContain("\0", "\uFFFD");
    assertThat(error.codePointCount(0, error.length())).isEqualTo(1_000);

    makeDue(eventId);
    assertThat(relay.relayBatch()).isEqualTo(1);
    assertThat(statusByEventId(eventId)).isEqualTo("PUBLISHED");
    assertThat(lastErrorByEventId(eventId)).isNull();
    assertThat(readEvents(EventTopics.STORAGE, eventId)).hasSize(1);
  }

  @Test
  @DisplayName("Prometheus는 갱신된 대기 표본과 태그별 발행 카운터를 노출한다")
  void scrapeReportsCachedBacklogAndAllResults() throws Exception {
    UUID eventId = publishCommitted(EventTopics.REVIEW, UUID.randomUUID().toString(), "backlog");
    jdbc.update(
        "update outbox_events set created_at = now() - interval '30 seconds' where event_id = ?",
        eventId);
    metrics.refreshBacklog();
    assertThat(registry.get(OutboxMetrics.LAG_SECONDS).gauge().value()).isGreaterThanOrEqualTo(30);

    assertThat(relay.relayBatch()).isEqualTo(1);
    String scrape = scrape();
    assertThat(scrape)
        .contains("deokhugam_outbox_pending_count 1.0", "deokhugam_outbox_lag_seconds ")
        .contains("deokhugam_outbox_publish_total{result=\"success\"} " + counter("success"))
        .contains("deokhugam_outbox_publish_total{result=\"fail\"} " + counter("fail"))
        .contains("deokhugam_outbox_publish_total{result=\"dead\"} " + counter("dead"));

    metrics.refreshBacklog();
    assertThat(scrape())
        .contains("deokhugam_outbox_pending_count 0.0", "deokhugam_outbox_lag_seconds 0.0");
  }

  @Test
  @DisplayName("브로커에 다섯 토픽을 등록하고 멱등 프로듀서 설정을 적용한다")
  void registersTopicsAndAppliesProducerSettings() throws Exception {
    List<String> topics =
        List.of(
            EventTopics.BOOK,
            EventTopics.REVIEW,
            EventTopics.NOTIFICATION,
            EventTopics.USER_ACTIVITY,
            EventTopics.STORAGE);
    try (Admin admin =
        Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers()))) {
      Map<String, TopicDescription> descriptions =
          admin.describeTopics(topics).allTopicNames().get(10, TimeUnit.SECONDS);
      assertThat(descriptions).containsOnlyKeys(topics);
      assertThat(descriptions.values())
          .allSatisfy(
              description ->
                  assertThat(description.partitions())
                      .hasSize(3)
                      .allSatisfy(partition -> assertThat(partition.replicas()).hasSize(1)));
    }
    ProducerConfig config =
        new ProducerConfig(kafka.getProducerFactory().getConfigurationProperties());
    assertThat(config.getBoolean(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG)).isTrue();
    assertThat(config.originals().get(ProducerConfig.ACKS_CONFIG)).isEqualTo("all");
    assertThat(config.getString(ProducerConfig.ACKS_CONFIG)).isEqualTo("-1");
    assertThat(config.getInt(ProducerConfig.RETRIES_CONFIG)).isEqualTo(3);
  }

  @Test
  @DisplayName("보존 기간이 지난 PUBLISHED만 지우고 최근 PUBLISHED와 PENDING은 남긴다")
  void cleanupOnlyRemovesExpiredPublished() {
    UUID expired = insertPublished(Instant.now().minus(Duration.ofDays(8)));
    UUID recent = insertPublished(Instant.now().minus(Duration.ofDays(1)));
    UUID pending = publishCommitted(EventTopics.STORAGE, UUID.randomUUID().toString(), "keep");

    int deleted = cleanup.cleanupPublished(Instant.now().minus(Duration.ofDays(7)));

    assertThat(deleted).isEqualTo(1);
    assertThat(exists(expired)).isFalse();
    assertThat(exists(recent)).isTrue();
    assertThat(statusByEventId(pending)).isEqualTo("PENDING");
  }

  private UUID publishCommitted(String topic, String partitionKey, String content) {
    return tx.execute(
        status ->
            publisher.publish(
                topic,
                partitionKey,
                "ReviewCreated",
                "review",
                partitionKey,
                Map.of("content", content)));
  }

  private void assertRetryDelay(UUID eventId, long seconds) {
    OffsetDateTime before =
        jdbc.queryForObject("select statement_timestamp()", OffsetDateTime.class);
    assertThat(relay.relayBatch()).isEqualTo(1);
    OffsetDateTime after =
        jdbc.queryForObject("select statement_timestamp()", OffsetDateTime.class);
    OffsetDateTime due =
        jdbc.queryForObject(
            "select next_attempt_at from outbox_events where event_id = ?",
            OffsetDateTime.class,
            eventId);
    assertThat(due).isBetween(before.plusSeconds(seconds), after.plusSeconds(seconds));
  }

  private UUID insertPublished(Instant publishedAt) {
    UUID id = UUID.randomUUID();
    UUID eventId = UUID.randomUUID();
    jdbc.update(
        """
        insert into outbox_events
            (id, event_id, aggregate_type, aggregate_id, event_type, topic, partition_key,
             payload, status, attempt_count, next_attempt_at, created_at, published_at)
        values (?, ?, 'review', ?, 'ReviewCreated', ?, ?, '{}', 'PUBLISHED', 0, now(), now(), ?)
        """,
        id,
        eventId,
        UUID.randomUUID().toString(),
        EventTopics.STORAGE,
        UUID.randomUUID().toString(),
        java.sql.Timestamp.from(publishedAt));
    return eventId;
  }

  private void makeDue(UUID eventId) {
    jdbc.update(
        "update outbox_events set next_attempt_at = now() - interval '1 second'"
            + " where event_id = ?",
        eventId);
  }

  private int countOutbox() {
    return jdbc.queryForObject("select count(*) from outbox_events", Integer.class);
  }

  private boolean exists(UUID eventId) {
    Integer count =
        jdbc.queryForObject(
            "select count(*) from outbox_events where event_id = ?", Integer.class, eventId);
    return count != null && count > 0;
  }

  private String statusByEventId(UUID eventId) {
    return jdbc.queryForObject(
        "select status from outbox_events where event_id = ?", String.class, eventId);
  }

  private int attemptCountByEventId(UUID eventId) {
    return jdbc.queryForObject(
        "select attempt_count from outbox_events where event_id = ?", Integer.class, eventId);
  }

  private String lastErrorByEventId(UUID eventId) {
    return jdbc.queryForObject(
        "select last_error from outbox_events where event_id = ?", String.class, eventId);
  }

  private boolean isPublished(UUID eventId) {
    Boolean published =
        jdbc.queryForObject(
            "select published_at is not null from outbox_events where event_id = ?",
            Boolean.class,
            eventId);
    return Boolean.TRUE.equals(published);
  }

  private double counter(String result) {
    return registry.get(OutboxMetrics.PUBLISH).tag("result", result).counter().count();
  }

  private String scrape() throws Exception {
    return mvc.perform(get("/actuator/prometheus"))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private List<ConsumerRecord<String, String>> readEvents(String topic, UUID... eventIds) {
    List<ConsumerRecord<String, String>> matches = new ArrayList<>();
    List<String> ids = Arrays.stream(eventIds).map(UUID::toString).toList();
    try (Consumer<String, String> consumer = newConsumer()) {
      Duration timeout = Duration.ofSeconds(10);
      List<TopicPartition> partitions =
          consumer.partitionsFor(topic, timeout).stream()
              .map(partition -> new TopicPartition(topic, partition.partition()))
              .toList();
      consumer.assign(partitions);
      consumer.beginningOffsets(partitions, timeout).forEach(consumer::seek);
      Map<TopicPartition, Long> end = consumer.endOffsets(partitions, timeout);

      Instant deadline = Instant.now().plus(timeout);
      while (partitions.stream()
          .anyMatch(partition -> consumer.position(partition) < end.get(partition))) {
        assertThat(Instant.now()).isBefore(deadline);
        for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(250))) {
          if (ids.contains(header(record, OutboxPollingRelay.HEADER_EVENT_ID))) {
            matches.add(record);
          }
        }
      }
    }
    return matches;
  }

  private Consumer<String, String> newConsumer() {
    return new KafkaConsumer<>(
        Map.of(
            ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
            bootstrapServers(),
            ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG,
            false,
            ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG,
            StringDeserializer.class,
            ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,
            StringDeserializer.class));
  }

  private String bootstrapServers() {
    return String.join(",", connectionDetails.getBootstrapServers());
  }

  private String header(ConsumerRecord<String, String> record, String name) {
    return header(record.headers().lastHeader(name));
  }

  private String header(Header header) {
    return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
  }
}
