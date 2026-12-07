package com.sprint.deokhugam.common.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sprint.deokhugam.book.adapter.persistence.BookJpaRepository;
import com.sprint.deokhugam.book.application.provided.command.BookRemover;
import com.sprint.deokhugam.book.application.required.ThumbnailStoragePort;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.comment.adapter.persistence.CommentJpaRepository;
import com.sprint.deokhugam.comment.application.dto.CommentCreateRequest;
import com.sprint.deokhugam.comment.application.provided.CommentUseCase;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import com.sprint.deokhugam.dashboard.book.adapter.persistence.PopularBookJpaRepository;
import com.sprint.deokhugam.dashboard.book.domain.PopularBook;
import com.sprint.deokhugam.notification.application.NotificationApplicationService;
import com.sprint.deokhugam.notification.domain.NotifyEvent;
import com.sprint.deokhugam.review.adapter.persistence.ReviewJpaRepository;
import com.sprint.deokhugam.review.application.ReviewUseCase;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import com.sprint.deokhugam.support.SecurityTestHelper;
import com.sprint.deokhugam.user.adapter.persistence.UserJpaRepository;
import com.sprint.deokhugam.user.application.provided.command.UserActivityCommand;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.Password;
import com.sprint.deokhugam.user.domain.User;
import com.sprint.deokhugam.user.domain.ranking.UserActivityEvent;
import com.sprint.deokhugam.user.domain.ranking.UserRankingStats;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// 기본 outbox-kafka 경로를 PostgreSQL + Redis + Kafka로 끝까지 검증한다
@SpringBootTest(properties = "app.events.delivery-mode=outbox-kafka")
@AutoConfigureMockMvc
@AutoConfigureMetrics
@MockitoSpyBean(types = KafkaTemplate.class)
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
@Tag("postgres")
class OutboxKafkaEdaIntegrationTest {

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final Duration TIMEOUT = Duration.ofSeconds(30);

  @Autowired JdbcTemplate jdbc;
  @Autowired OutboxPollingRelay relay;
  @Autowired OutboxEventPublisher outboxEventPublisher;
  @Autowired MeterRegistry registry;
  @Autowired MockMvc mvc;
  @Autowired KafkaTemplate<String, String> kafka;
  @Autowired PlatformTransactionManager transactionManager;
  @Autowired IdempotentEventExecutor executor;
  @Autowired UserActivityCommand userActivityCommand;
  @Autowired DeadLetterAdminService dlqAdmin;

  @Autowired UserJpaRepository users;
  @Autowired BookJpaRepository books;
  @Autowired ReviewJpaRepository reviews;
  @Autowired CommentJpaRepository comments;
  @Autowired PopularBookJpaRepository popularBooks;

  @Autowired ReviewUseCase reviewUseCase;
  @Autowired CommentUseCase commentUseCase;
  @Autowired BookRemover bookRemover;

  @MockitoBean ThumbnailStoragePort thumbnailStoragePort;
  @MockitoSpyBean NotificationApplicationService notificationApplicationService;

  private TransactionTemplate tx;

  @BeforeEach
  void setUp() {
    tx = new TransactionTemplate(transactionManager);
  }

  @AfterEach
  void cleanUp() {
    jdbc.execute(
        """
        truncate table users, books, reviews, comments, review_likes, notifications,
                       popular_books, popular_reviews, outbox_events, processed_events,
                       dead_letter_events cascade
        """);
  }

  @Test
  @DisplayName("좋아요 추가 → 아웃박스 릴레이 → Kafka 소비로 알림과 활동 점수가 반영된다")
  void likeAddsNotificationAndActivityScore() {
    User author = newUser("작성자");
    User actor = newUser("행위자");
    Review review = newReview(author);

    reviewUseCase.toggleLike(review.getId(), actor.getId());
    relayUntilDrained();

    await(() -> count("select count(*) from notifications where user_id = ?", author.getId()) == 1);
    await(() -> reviewLikeCount(author.getId()) == 1);
    await(() -> participatedLikeCount(actor.getId()) == 1);

    assertThat(count("select count(*) from notifications where user_id = ?", author.getId()))
        .isEqualTo(1);
    assertThat(reviewLikeCount(author.getId())).isEqualTo(1);
    assertThat(participatedLikeCount(actor.getId())).isEqualTo(1);
  }

  @Test
  @DisplayName("좋아요 취소는 LikeRemoved로 행위자·작성자 점수를 정확히 1 차감한다")
  void likeRemovedDecreasesScore() {
    User author = newUser("작성자");
    User actor = newUser("행위자");
    Review review = newReview(author);

    reviewUseCase.toggleLike(review.getId(), actor.getId());
    relayUntilDrained();
    await(() -> reviewLikeCount(author.getId()) == 1);
    await(() -> participatedLikeCount(actor.getId()) == 1);

    reviewUseCase.toggleLike(review.getId(), actor.getId());
    relayUntilDrained();

    await(() -> reviewLikeCount(author.getId()) == 0);
    await(() -> participatedLikeCount(actor.getId()) == 0);
    assertThat(reviewLikeCount(author.getId())).isZero();
    assertThat(participatedLikeCount(actor.getId())).isZero();
  }

  @Test
  @DisplayName("동시에 넣은 20건 댓글이 작성자 댓글 지표 20과 알림 20으로 정확히 반영된다")
  void concurrentCommentsLoseNoUpdate() throws Exception {
    User author = newUser("작성자");
    List<User> actors = new ArrayList<>();
    List<Review> reviewList = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      actors.add(newUser("행위자" + i));
      reviewList.add(newReview(author));
    }

    try (ExecutorService pool = Executors.newFixedThreadPool(20)) {
      List<Future<?>> futures = new ArrayList<>();
      for (int i = 0; i < 20; i++) {
        int index = i;
        futures.add(
            pool.submit(
                () ->
                    commentUseCase.create(
                        new CommentCreateRequest(
                            reviewList.get(index).getId(),
                            actors.get(index).getId(),
                            "댓글 " + index))));
      }
      for (Future<?> future : futures) {
        future.get();
      }
    }

    relayUntilDrained();

    await(() -> reviewCommentCount(author.getId()) == 20);
    await(
        () -> count("select count(*) from notifications where user_id = ?", author.getId()) == 20);

    assertThat(reviewCommentCount(author.getId())).isEqualTo(20);
    assertThat(count("select count(*) from notifications where user_id = ?", author.getId()))
        .isEqualTo(20);
  }

  @Test
  @DisplayName("같은 eventId를 두 번 소비해도 핸들러는 한 번만 돌고 중복 카운터가 오른다")
  void duplicateConsumptionIsIdempotent() {
    User author = newUser("작성자");
    Review review = newReview(author);
    UUID eventId = UUID.randomUUID();
    String payload =
        """
        {"eventId":"%s","eventType":"NOTIFICATION_LIKE","payload":{"reviewId":"%s","userId":"%s","actorName":"중복"}}
        """
            .formatted(eventId, review.getId(), author.getId());

    double before = duplicateCounter(ConsumerGroups.NOTIFICATION);
    sendNotification(eventId, payload);
    sendNotification(eventId, payload);

    await(() -> count("select count(*) from notifications where user_id = ?", author.getId()) == 1);
    await(() -> duplicateCounter(ConsumerGroups.NOTIFICATION) == before + 1);

    assertThat(count("select count(*) from notifications where user_id = ?", author.getId()))
        .isEqualTo(1);
    assertThat(duplicateCounter(ConsumerGroups.NOTIFICATION)).isEqualTo(before + 1);
  }

  @Test
  @DisplayName("멱등 처리 트랜잭션이 롤백되면 알림과 활동 점수도 함께 롤백된다")
  void rollsBackMarkerAndDatabaseHandlersTogether() {
    User author = newUser("작성자");
    Review review = newReview(author);
    UUID eventId = UUID.randomUUID();
    UserActivityEvent activity =
        UserActivityEvent.ofAuthor(
            UserActivityEvent.LIKE_ADDED,
            author.getId(),
            author.getId(),
            review.getId(),
            review.getCreatedAt(),
            Instant.now());

    tx.executeWithoutResult(
        status -> {
          executor.execute(
              ConsumerGroups.NOTIFICATION,
              eventId,
              () -> notificationApplicationService.notifyLike(review.getId(), "좋아요"));
          executor.execute(
              ConsumerGroups.USER_ACTIVITY, eventId, () -> userActivityCommand.apply(activity));
          assertThat(count("select count(*) from processed_events where event_id = ?", eventId))
              .isEqualTo(2);
          status.setRollbackOnly();
        });

    assertThat(count("select count(*) from processed_events where event_id = ?", eventId)).isZero();
    assertThat(count("select count(*) from notifications where user_id = ?", author.getId()))
        .isZero();
    assertThat(reviewLikeCount(author.getId())).isZero();
  }

  @Test
  @DisplayName("소비 예외는 재시도 뒤 .DLT로 가고 ADMIN만 조회·재발행할 수 있다")
  void retryGoesToDlqAndAdminReplays() throws Exception {
    User author = newUser("작성자");
    Review review = newReview(author);
    doThrow(new IllegalStateException("boom"))
        .when(notificationApplicationService)
        .notifyLike(eq(review.getId()), anyString());

    double dlqBefore = dlqCounter(EventTopics.NOTIFICATION);
    UUID eventId = publishNotification(review, author);
    relayUntilDrained();

    await(() -> failedDlqCount(eventId) == 1);
    await(() -> dlqCounter(EventTopics.NOTIFICATION) >= dlqBefore + 1);
    UUID dlqId =
        jdbc.queryForObject(
            "select id from dead_letter_events where event_id = ? and status = 'FAILED'",
            UUID.class,
            eventId);
    assertThat(dlqId).isNotNull();
    assertThat(processedCount(eventId)).isZero();
    assertThat(count("select count(*) from notifications where user_id = ?", author.getId()))
        .isZero();
    verify(notificationApplicationService, times(3)).notifyLike(eq(review.getId()), anyString());
    verify(kafka)
        .send(
            argThat(
                (ProducerRecord<String, String> record) ->
                    matches(record, EventTopics.dlt(EventTopics.NOTIFICATION), eventId)));
    assertThat(dlqCounter(EventTopics.NOTIFICATION)).isEqualTo(dlqBefore + 1);

    mvc.perform(get("/api/admin/dlq").with(SecurityTestHelper.authUser(UUID.randomUUID())))
        .andExpect(status().isForbidden());
    mvc.perform(
            get("/api/admin/dlq")
                .param("limit", "-1")
                .with(SecurityTestHelper.authAdmin(UUID.randomUUID())))
        .andExpect(status().isBadRequest());
    mvc.perform(
            post("/api/admin/dlq/{id}/replay", dlqId)
                .with(SecurityTestHelper.authUser(UUID.randomUUID())))
        .andExpect(status().isForbidden());
    mvc.perform(
            get("/api/admin/dlq")
                .param("status", "FAILED")
                .with(SecurityTestHelper.authAdmin(UUID.randomUUID())))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].id").value(dlqId.toString()));

    doReturn(CompletableFuture.failedFuture(new IllegalStateException("발행 실패")))
        .when(kafka)
        .send(
            argThat(
                (ProducerRecord<String, String> record) ->
                    matches(record, EventTopics.NOTIFICATION, eventId)));
    assertThatThrownBy(() -> dlqAdmin.replay(dlqId)).isInstanceOf(CompletionException.class);
    assertThat(failedDlqCount(eventId)).isEqualTo(1);

    doCallRealMethod().when(notificationApplicationService).notifyLike(any(), any());
    doCallRealMethod()
        .when(kafka)
        .send(
            argThat(
                (ProducerRecord<String, String> record) ->
                    matches(record, EventTopics.NOTIFICATION, eventId)));
    CountDownLatch start = new CountDownLatch(1);
    try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
      Future<Integer> first = pool.submit(() -> replayStatus(dlqId, start));
      Future<Integer> second = pool.submit(() -> replayStatus(dlqId, start));
      start.countDown();
      assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(200, 409);
    }
    // 최초 발행, 실패한 재발행 시도, 동시 요청 중 성공한 재발행만 호출된다.
    verify(kafka, times(3))
        .send(
            argThat(
                (ProducerRecord<String, String> record) ->
                    matches(record, EventTopics.NOTIFICATION, eventId)));

    await(() -> count("select count(*) from notifications where user_id = ?", author.getId()) == 1);
    assertThat(
            jdbc.queryForObject(
                "select status from dead_letter_events where id = ?", String.class, dlqId))
        .isEqualTo("REPLAYED");
  }

  @Test
  @DisplayName("삭제된 리뷰나 탈퇴 회원에게는 알림 없이 처리 완료를 기록한다")
  void skipsDeletedNotificationTargets() {
    User author = newUser("작성자");
    Review deletedReview = newReview(author);
    jdbc.update("update reviews set deleted_at = now() where id = ?", deletedReview.getId());
    UUID deletedReviewEvent = publishNotification(deletedReview, author);

    User withdrawn = newUser("탈퇴회원");
    Review remainingReview = newReview(withdrawn);
    jdbc.update("update users set deleted_at = now() where id = ?", withdrawn.getId());
    UUID withdrawnEvent = publishNotification(remainingReview, withdrawn);
    relayUntilDrained();

    await(() -> processedCount(deletedReviewEvent) == 1 && processedCount(withdrawnEvent) == 1);
    assertThat(
            count(
                "select count(*) from notifications where user_id in (?, ?)",
                author.getId(),
                withdrawn.getId()))
        .isZero();
    assertThat(failedDlqCount(deletedReviewEvent)).isZero();
    assertThat(failedDlqCount(withdrawnEvent)).isZero();
  }

  @Test
  @DisplayName("UUID 형식이 잘못된 이벤트는 DLT로 보내고 같은 파티션의 다음 알림을 처리한다")
  void malformedEventDoesNotBlockPartition() {
    User author = newUser("작성자");
    Review review = newReview(author);
    String key = author.getId().toString();
    ProducerRecord<String, String> malformed =
        new ProducerRecord<>(EventTopics.NOTIFICATION, key, "{}");
    malformed.headers().add(OutboxPollingRelay.HEADER_EVENT_ID, bytes("invalid-id"));
    kafka.send(malformed).join();
    UUID valid = publishNotification(review, author);
    relayUntilDrained();

    await(() -> processedCount(valid) == 1);
    assertThat(
            count(
                "select count(*) from dead_letter_events where partition_key = ? and event_id is null and consumer_group = ?",
                key,
                ConsumerGroups.NOTIFICATION))
        .isEqualTo(1);
    assertThat(count("select count(*) from notifications where user_id = ?", author.getId()))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("도서 논리·영구 삭제가 인기 도서 제거와 썸네일 삭제로 이어진다")
  void bookDeleteCleansUpPopularBookAndThumbnail() {
    List<String> deletedKeys = Collections.synchronizedList(new ArrayList<>());
    doAnswer(
            invocation -> {
              throw new IllegalStateException("S3 일시 오류");
            })
        .doAnswer(
            invocation -> {
              deletedKeys.add(invocation.getArgument(0));
              return null;
            })
        .when(thumbnailStoragePort)
        .deleteOrThrow(anyString());

    Book soft = newBook("논리", "https://bucket.deokhugam/books/soft.png");
    popularBooks.save(
        PopularBook.create(soft, RankingPeriod.ALL_TIME, LocalDate.now(SEOUL), 1, 5, 1));
    bookRemover.delete(soft.getId());
    relayUntilDrained();
    await(() -> count("select count(*) from popular_books where book_id = ?", soft.getId()) == 0);
    assertThat(count("select count(*) from popular_books where book_id = ?", soft.getId()))
        .isZero();

    Book hard = newBook("영구", "https://bucket.deokhugam/books/hard.png");
    popularBooks.save(
        PopularBook.create(hard, RankingPeriod.ALL_TIME, LocalDate.now(SEOUL), 1, 5, 1));
    bookRemover.hardDelete(hard.getId());
    relayUntilDrained();

    await(() -> count("select count(*) from popular_books where book_id = ?", hard.getId()) == 0);
    await(() -> deletedKeys.contains("books/hard.png"));
    assertThat(deletedKeys).contains("books/hard.png");
    verify(thumbnailStoragePort, times(2)).deleteOrThrow("books/hard.png");
  }

  @Test
  @DisplayName("book 패키지는 dashboard를 import하지 않는다")
  void bookPackageDoesNotDependOnDashboard() throws IOException {
    Path root = Path.of("src/main/java/com/sprint/deokhugam/book");
    try (Stream<Path> files = Files.walk(root)) {
      List<String> offenders =
          files
              .filter(path -> path.toString().endsWith(".java"))
              .filter(path -> read(path).contains("com.sprint.deokhugam.dashboard"))
              .map(Path::toString)
              .toList();
      assertThat(offenders).isEmpty();
    }
  }

  private String read(Path path) {
    try {
      return Files.readString(path);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private int replayStatus(UUID id, CountDownLatch start) throws Exception {
    assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
    return mvc.perform(
            post("/api/admin/dlq/{id}/replay", id)
                .with(SecurityTestHelper.authAdmin(UUID.randomUUID())))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  private boolean matches(ProducerRecord<String, String> record, String topic, UUID eventId) {
    if (record == null || !topic.equals(record.topic())) {
      return false;
    }
    var header = record.headers().lastHeader(OutboxPollingRelay.HEADER_EVENT_ID);
    return header != null
        && eventId.toString().equals(new String(header.value(), StandardCharsets.UTF_8));
  }

  private UUID publishNotification(Review review, User author) {
    return tx.execute(
        status ->
            outboxEventPublisher.publish(
                EventTopics.NOTIFICATION,
                author.getId().toString(),
                NotifyEvent.LIKE,
                "review",
                review.getId().toString(),
                NotifyEvent.like(review.getId(), author.getId(), "재발행")));
  }

  private void sendNotification(UUID eventId, String value) {
    ProducerRecord<String, String> record =
        new ProducerRecord<>(EventTopics.NOTIFICATION, eventId.toString(), value);
    record.headers().add(OutboxPollingRelay.HEADER_EVENT_ID, bytes(eventId.toString()));
    record.headers().add(OutboxPollingRelay.HEADER_EVENT_TYPE, bytes(NotifyEvent.LIKE));
    kafka.send(record).join();
  }

  private static byte[] bytes(String value) {
    return value.getBytes(StandardCharsets.UTF_8);
  }

  private User newUser(String nickname) {
    User user =
        User.create(
            nickname,
            Email.to(nickname + "-" + UUID.randomUUID() + "@example.com"),
            Password.to("abcd1234!"));
    user.initializeRankingStats(LocalDate.now(SEOUL));
    return users.save(user);
  }

  private Review newReview(User author) {
    Book book = newBook(UUID.randomUUID().toString(), null);
    return reviews.save(Review.create(4, "리뷰", author, book));
  }

  private Book newBook(String title, String thumbnailUrl) {
    return books.save(
        Book.create(title, "저자", "소개", "출판사", LocalDate.of(2020, 1, 1), null, thumbnailUrl));
  }

  private void relayUntilDrained() {
    for (int i = 0; i < 200; i++) {
      if (relay.relayBatch() == 0) {
        return;
      }
    }
    throw new AssertionError("아웃박스 릴레이가 비워지지 않음");
  }

  private void await(Supplier<Boolean> condition) {
    Instant deadline = Instant.now().plus(TIMEOUT);
    while (Instant.now().isBefore(deadline)) {
      if (Boolean.TRUE.equals(condition.get())) {
        return;
      }
      try {
        Thread.sleep(50);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
    }
    throw new AssertionError("조건이 제한 시간 안에 만족되지 않음");
  }

  private int count(String sql, Object... args) {
    Integer value = jdbc.queryForObject(sql, Integer.class, args);
    return value == null ? 0 : value;
  }

  private int failedDlqCount(UUID eventId) {
    return count(
        "select count(*) from dead_letter_events where event_id = ? and status = 'FAILED'",
        eventId);
  }

  private int processedCount(UUID eventId) {
    return count("select count(*) from processed_events where event_id = ?", eventId);
  }

  private long reviewLikeCount(UUID userId) {
    return stats(userId).current().allTime().metrics().reviewLikeCount();
  }

  private long reviewCommentCount(UUID userId) {
    return stats(userId).current().allTime().metrics().reviewCommentCount();
  }

  private long participatedLikeCount(UUID userId) {
    return stats(userId).current().allTime().metrics().participatedLikeCount();
  }

  private UserRankingStats stats(UUID userId) {
    return users.findById(userId).orElseThrow().getRankingStats();
  }

  private double duplicateCounter(String group) {
    Counter counter =
        registry.find(IdempotentEventExecutor.DUPLICATE).tag("group", group).counter();
    return counter == null ? 0 : counter.count();
  }

  private double dlqCounter(String topic) {
    Counter counter =
        registry.find(DlqRecordingPublishingRecoverer.DLQ).tag("topic", topic).counter();
    return counter == null ? 0 : counter.count();
  }
}
