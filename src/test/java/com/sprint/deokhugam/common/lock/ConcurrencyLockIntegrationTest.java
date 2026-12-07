package com.sprint.deokhugam.common.lock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sprint.deokhugam.book.adapter.persistence.BookJpaRepository;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.comment.application.dto.CommentCreateRequest;
import com.sprint.deokhugam.comment.application.provided.CommentUseCase;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import com.sprint.deokhugam.review.adapter.persistence.ReviewJpaRepository;
import com.sprint.deokhugam.review.application.ReviewUseCase;
import com.sprint.deokhugam.review.application.dto.req.CreateReviewCommand;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import com.sprint.deokhugam.user.adapter.persistence.UserJpaRepository;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.Password;
import com.sprint.deokhugam.user.domain.User;
import com.sprint.deokhugam.user.domain.ranking.UserRankingStats;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureMetrics
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
// 스레드마다 커넥션을 잡은 채 커밋 후 리스너가 새 커넥션을 요청하므로 풀을 스레드 수보다 크게 둔다
@TestPropertySource(
    properties = {
      "spring.datasource.hikari.maximum-pool-size=32",
      "app.events.delivery-mode=in-process",
      "management.endpoints.web.exposure.include=health,info,prometheus"
    })
class ConcurrencyLockIntegrationTest {

  static final int THREADS = 30;
  static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Seoul"));

  @Autowired MockMvc mvc;
  @Autowired CommentUseCase comments;
  @Autowired LockMetrics lockMetrics;
  @Autowired UserJpaRepository outerUsers;
  @Autowired BookJpaRepository outerBooks;
  @Autowired ReviewJpaRepository outerReviewRepository;
  @Autowired JdbcTemplate outerJdbc;

  @AfterEach
  void truncate() {
    outerJdbc.execute("truncate table users, books cascade");
  }

  @Test
  void 같은_리뷰의_댓글을_동시에_작성하고_삭제해도_댓글_수가_맞다() throws Exception {
    Fixture fixture = new Fixture(outerUsers, outerBooks, outerReviewRepository);
    User writer = fixture.users(1).getFirst();
    UUID reviewId = fixture.review(writer).getId();
    List<UUID> commentIds = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      commentIds.add(
          comments.create(new CommentCreateRequest(reviewId, writer.getId(), "댓글 " + i)).id());
    }

    // 0~9 논리 삭제, 10~14 물리 삭제, 15~19는 같은 댓글을 논리·물리 삭제로 두 번씩, 나머지는 새 댓글 작성
    List<String> results =
        concurrently(
            THREADS,
            i -> {
              if (i < 10) {
                comments.softDelete(commentIds.get(i), writer.getId());
              } else if (i < 15) {
                comments.hardDelete(commentIds.get(i), writer.getId());
              } else if (i < 20) {
                comments.softDelete(commentIds.get(i), writer.getId());
              } else if (i < 25) {
                comments.hardDelete(commentIds.get(i - 5), writer.getId());
              } else {
                comments.create(new CommentCreateRequest(reviewId, writer.getId(), "새 댓글 " + i));
              }
            });

    assertThat(results).doesNotContain("COMMON_INTERNAL_ERROR");
    Integer commentCount =
        outerJdbc.queryForObject(
            "select comment_count from reviews where id = ?", Integer.class, reviewId);
    Integer activeComments =
        outerJdbc.queryForObject(
            "select count(*) from comments where review_id = ? and deleted_at is null",
            Integer.class,
            reviewId);
    assertThat(commentCount).isEqualTo(activeComments).isEqualTo(5);
  }

  @Test
  void 락_메트릭은_Timer와_Counter가_Prometheus_이름_충돌_없이_함께_노출된다() throws Exception {
    lockMetrics.acquired(LockStrategy.REDISSON, LockResource.BOOK_RATING, 1_000_000);
    lockMetrics.count(LockStrategy.REDISSON, LockResource.BOOK_RATING, LockOutcome.TIMEOUT);

    String scrape =
        mvc.perform(get("/actuator/prometheus"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(scrape)
        .contains(
            "deokhugam_lock_acquire_seconds_count{resource=\"book_rating\",strategy=\"redisson\"}",
            "deokhugam_lock_acquire_seconds_sum{resource=\"book_rating\",strategy=\"redisson\"}",
            "deokhugam_lock_acquire_total{outcome=\"acquired\",resource=\"book_rating\",strategy=\"redisson\"}",
            "deokhugam_lock_acquire_total{outcome=\"timeout\",resource=\"book_rating\",strategy=\"redisson\"}");
  }

  // 전략마다 컨텍스트를 따로 띄워 같은 시나리오를 돌린다
  abstract class StrategyContract {

    @Autowired ReviewUseCase reviews;
    @Autowired UserJpaRepository users;
    @Autowired BookJpaRepository books;
    @Autowired ReviewJpaRepository reviewRepository;
    @Autowired JdbcTemplate jdbc;

    abstract LockStrategy strategy();

    Fixture fixture() {
      return new Fixture(users, books, reviewRepository);
    }

    @Test
    void 같은_사용자가_같은_도서에_동시에_10번_작성하면_1건만_저장된다() throws Exception {
      Fixture fixture = fixture();
      User user = fixture.users(1).getFirst();
      UUID bookId = fixture.book().getId();

      List<String> results =
          concurrently(
              10,
              i ->
                  reviews.createReview(
                      new CreateReviewCommand(user.getId(), bookId, 5, "동시 작성 " + i)));

      assertThat(count(results))
          .containsExactlyInAnyOrderEntriesOf(Map.of("OK", 1L, "REVIEW_ALREADY_EXISTS", 9L));
      assertThat(
              jdbc.queryForObject(
                  "select count(*) from reviews where user_id = ? and book_id = ? and deleted_at is null",
                  Integer.class,
                  user.getId(),
                  bookId))
          .isOne();
      assertBookStatsMatch(bookId);
    }

    @Test
    void 서로_다른_사용자가_같은_도서에_동시에_작성해도_도서_집계가_맞다() throws Exception {
      Fixture fixture = fixture();
      List<User> writers = fixture.users(THREADS);
      UUID bookId = fixture.book().getId();

      List<String> results =
          concurrently(
              THREADS,
              i ->
                  reviews.createReview(
                      new CreateReviewCommand(
                          writers.get(i).getId(), bookId, i % 5 + 1, "리뷰 " + i)));

      expectAllSucceededOrConflicted(results);
      Integer reviewCount =
          jdbc.queryForObject("select review_count from books where id = ?", Integer.class, bookId);
      assertThat(reviewCount).isEqualTo(count(results).getOrDefault("OK", 0L).intValue());
      assertBookStatsMatch(bookId);
    }

    @Test
    void 같은_도서의_리뷰를_동시에_수정하고_삭제해도_도서_집계가_맞다() throws Exception {
      Fixture fixture = fixture();
      List<User> writers = fixture.users(THREADS);
      UUID bookId = fixture.book().getId();
      List<UUID> reviewIds = new ArrayList<>();
      for (int i = 0; i < THREADS; i++) {
        reviewIds.add(
            reviews
                .createReview(new CreateReviewCommand(writers.get(i).getId(), bookId, 3, "원본"))
                .id());
      }

      List<String> results =
          concurrently(
              THREADS,
              i -> {
                UUID writerId = writers.get(i).getId();
                switch (i % 3) {
                  case 0 -> reviews.updateReview(writerId, reviewIds.get(i), "수정", 5);
                  case 1 -> reviews.softDeleteReview(reviewIds.get(i), writerId);
                  default -> reviews.hardDeleteReview(reviewIds.get(i), writerId);
                }
              });

      expectAllSucceededOrConflicted(results);
      assertBookStatsMatch(bookId);
    }

    @Test
    void 서로_다른_사용자가_같은_리뷰에_동시에_좋아요해도_좋아요_수가_맞다() throws Exception {
      Fixture fixture = fixture();
      List<User> likers = fixture.users(THREADS + 1);
      UUID reviewId = fixture.review(likers.getLast()).getId();

      List<String> results =
          concurrently(THREADS, i -> reviews.toggleLike(reviewId, likers.get(i).getId()));

      expectAllSucceededOrConflicted(results);
      long liked = count(results).getOrDefault("OK", 0L);
      Integer likeCount =
          jdbc.queryForObject(
              "select like_count from reviews where id = ?", Integer.class, reviewId);
      Integer likedRows =
          jdbc.queryForObject(
              "select count(*) from review_likes where review_id = ? and liked",
              Integer.class,
              reviewId);
      assertThat(likeCount).isEqualTo(likedRows).isEqualTo((int) liked);
      // 커밋 후 리스너(REQUIRES_NEW)가 좋아요마다 알림을 남긴다
      assertThat(
              jdbc.queryForObject(
                  "select count(*) from notifications where review_id = ?",
                  Integer.class,
                  reviewId))
          .isEqualTo((int) liked);
    }

    // 낙관적 재시도는 재시도를 다 써서 409로 끝날 수 있다. 다른 전략은 모두 성공해야 한다
    void expectAllSucceededOrConflicted(List<String> results) {
      if (strategy() == LockStrategy.OPTIMISTIC_RETRY) {
        assertThat(results).allMatch(r -> r.equals("OK") || r.equals("COMMON_CONFLICT"));
        assertThat(results).contains("OK");
      } else {
        assertThat(results).containsOnly("OK");
      }
    }

    void assertBookStatsMatch(UUID bookId) {
      Map<String, Object> stats =
          jdbc.queryForMap(
              """
              select b.review_count, b.rating_sum,
                     (select count(*) from reviews r where r.book_id = b.id and r.deleted_at is null) as actual_count,
                     (select coalesce(sum(r.rating), 0) from reviews r where r.book_id = b.id and r.deleted_at is null) as actual_sum
              from books b where b.id = ?
              """,
              bookId);
      assertThat(((Number) stats.get("review_count")).longValue())
          .isEqualTo(((Number) stats.get("actual_count")).longValue());
      assertThat(((Number) stats.get("rating_sum")).longValue())
          .isEqualTo(((Number) stats.get("actual_sum")).longValue());
    }

    @AfterEach
    void truncateStrategyData() {
      jdbc.execute("truncate table users, books cascade");
    }
  }

  @Nested
  @TestPropertySource(
      properties = {
        "app.lock.book-rating-strategy=optimistic-retry",
        "app.lock.review-like-strategy=optimistic-retry"
      })
  class OptimisticRetry extends StrategyContract {
    @Override
    LockStrategy strategy() {
      return LockStrategy.OPTIMISTIC_RETRY;
    }
  }

  @Nested
  @TestPropertySource(
      properties = {
        "app.lock.book-rating-strategy=pessimistic",
        "app.lock.review-like-strategy=pessimistic"
      })
  class Pessimistic extends StrategyContract {
    @Override
    LockStrategy strategy() {
      return LockStrategy.PESSIMISTIC;
    }
  }

  @Nested
  @TestPropertySource(
      properties = {
        "app.lock.book-rating-strategy=redisson",
        "app.lock.review-like-strategy=redisson"
      })
  class Redisson extends StrategyContract {

    @Autowired DistributedLockExecutor executor;
    @Autowired RedissonClient redisson;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired LockProperties properties;
    @Autowired MeterRegistry meters;

    @Override
    LockStrategy strategy() {
      return LockStrategy.REDISSON;
    }

    @Test
    void 트랜잭션이_커밋된_뒤에_락을_해제한다() {
      UUID key = UUID.randomUUID();
      RLock lock = redisson.getLock(LockResource.BOOK_RATING.key(key));
      AtomicBoolean lockedAtCommit = new AtomicBoolean();
      double acquired = acquiredCount();

      executor.execute(
          LockResource.BOOK_RATING,
          key,
          () -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                  @Override
                  public void afterCommit() {
                    lockedAtCommit.set(lock.isLocked());
                  }
                });
            return null;
          });

      assertThat(lockedAtCommit).isTrue();
      assertThat(lock.isLocked()).isFalse();
      assertThat(acquiredCount()).isEqualTo(acquired + 1);
      assertThat(
              meters
                  .get(LockMetrics.NAME)
                  .tags("strategy", "redisson", "resource", "book_rating")
                  .timer()
                  .count())
          .isPositive();
    }

    @Test
    void 대기_시간_안에_락을_얻지_못하면_409로_실패하고_작업을_실행하지_않는다() throws Exception {
      UUID key = UUID.randomUUID();
      SimpleMeterRegistry registry = new SimpleMeterRegistry();
      LockProperties shortWait =
          new LockProperties(
              LockStrategy.REDISSON,
              LockStrategy.REDISSON,
              properties.optimistic(),
              new LockProperties.Redisson(Duration.ofMillis(200), Duration.ofMillis(-1)));
      DistributedLockExecutor shortWaitExecutor =
          new DistributedLockExecutor(
              redisson, transactionManager, shortWait, new LockMetrics(registry));

      ExecutorService holder = Executors.newSingleThreadExecutor();
      CountDownLatch locked = new CountDownLatch(1);
      CountDownLatch release = new CountDownLatch(1);
      Future<?> holding =
          holder.submit(
              () -> {
                RLock lock = redisson.getLock(LockResource.REVIEW_LIKE.key(key));
                lock.lock();
                locked.countDown();
                try {
                  release.await(10, TimeUnit.SECONDS);
                } finally {
                  lock.unlock();
                }
                return null;
              });
      try {
        assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
        AtomicBoolean ran = new AtomicBoolean();

        assertThatThrownBy(
                () ->
                    shortWaitExecutor.execute(
                        LockResource.REVIEW_LIKE,
                        key,
                        () -> {
                          ran.set(true);
                          return null;
                        }))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getErrorCode())
            .isEqualTo(CommonErrorCode.CONFLICT);
        assertThat(ran).isFalse();
        assertThat(
                registry
                    .get(LockMetrics.NAME)
                    .tags("strategy", "redisson", "resource", "review_like", "outcome", "timeout")
                    .counter()
                    .count())
            .isOne();
      } finally {
        release.countDown();
        holding.get(5, TimeUnit.SECONDS);
        holder.shutdown();
      }
    }

    @Test
    void 작업이_실패하면_롤백하고_락을_해제한다() {
      UUID key = UUID.randomUUID();
      RLock lock = redisson.getLock(LockResource.BOOK_RATING.key(key));
      TransactionTemplate check = new TransactionTemplate(transactionManager);

      assertThatThrownBy(
              () ->
                  executor.execute(
                      LockResource.BOOK_RATING,
                      key,
                      () -> {
                        jdbc.update(
                            "insert into books (id, created_at, title, author, description, publisher,"
                                + " published_date, review_count, rating_sum, rating, version)"
                                + " values (?, now(), '롤백', '저자', '소개', '출판사', current_date, 0, 0, 0, 0)",
                            key);
                        throw new IllegalStateException("실패");
                      }))
          .isInstanceOf(IllegalStateException.class);

      assertThat(lock.isLocked()).isFalse();
      Integer saved =
          check.execute(
              status ->
                  jdbc.queryForObject(
                      "select count(*) from books where id = ?", Integer.class, key));
      assertThat(saved).isZero();
    }

    private double acquiredCount() {
      return meters
          .counter(
              LockMetrics.NAME,
              "strategy",
              "redisson",
              "resource",
              "book_rating",
              "outcome",
              "acquired")
          .count();
    }
  }

  // 픽스처는 서비스가 새 트랜잭션에서 읽을 수 있게 먼저 커밋한다
  record Fixture(UserJpaRepository users, BookJpaRepository books, ReviewJpaRepository reviews) {

    List<User> users(int size) {
      return IntStream.range(0, size)
          .mapToObj(
              i -> {
                User user =
                    User.create(
                        "독자" + i,
                        Email.to(UUID.randomUUID() + "@example.com"),
                        Password.to("abcd1234!"));
                user.updateRankingStats(UserRankingStats.empty(TODAY.minusDays(1)).close(TODAY));
                return users.save(user);
              })
          .toList();
    }

    Book book() {
      return books.save(
          Book.create("동시성 도서", "저자", "소개", "출판사", LocalDate.of(2020, 1, 1), null, null));
    }

    Review review(User writer) {
      return reviews.save(Review.create(4, "핫 리뷰", writer, book()));
    }
  }

  // 모든 스레드가 준비된 뒤 한 번에 출발시키고, 결과를 OK 또는 에러 코드로 모은다
  static List<String> concurrently(int threads, IntConsumer task) throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    CountDownLatch ready = new CountDownLatch(threads);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<String>> futures = new ArrayList<>();
    for (int i = 0; i < threads; i++) {
      int index = i;
      futures.add(
          pool.submit(
              () -> {
                ready.countDown();
                start.await();
                try {
                  task.accept(index);
                  return "OK";
                } catch (BusinessException e) {
                  return e.getErrorCode().getCode();
                }
              }));
    }
    ready.await();
    start.countDown();
    List<String> results = new ArrayList<>();
    try {
      for (Future<String> future : futures) {
        results.add(future.get(60, TimeUnit.SECONDS));
      }
    } finally {
      pool.shutdownNow();
    }
    return results;
  }

  static Map<String, Long> count(List<String> results) {
    return results.stream()
        .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
  }
}
