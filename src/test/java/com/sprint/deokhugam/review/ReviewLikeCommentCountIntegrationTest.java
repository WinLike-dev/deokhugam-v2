package com.sprint.deokhugam.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.sprint.deokhugam.book.application.required.BookRepositoryPort;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.review.application.ReviewUseCase;
import com.sprint.deokhugam.review.application.required.ReviewRepositoryPort;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import com.sprint.deokhugam.user.application.required.UserRepositoryPort;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.Password;
import com.sprint.deokhugam.user.domain.User;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

// 좋아요 토글이 동시에 커밋된 댓글 수를 덮어쓰지 않는지 실제 PostgreSQL로 검증한다
@SpringBootTest(properties = "app.lock.review-like-strategy=optimistic-retry")
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
class ReviewLikeCommentCountIntegrationTest {

  @Autowired ReviewUseCase reviewUseCase;
  @Autowired UserRepositoryPort userRepositoryPort;
  @Autowired BookRepositoryPort bookRepositoryPort;
  @Autowired PlatformTransactionManager transactionManager;
  @Autowired JdbcTemplate jdbc;

  @MockitoSpyBean ReviewRepositoryPort reviewRepositoryPort;

  private TransactionTemplate nested;

  @BeforeEach
  void setUp() {
    jdbc.execute(
        """
        truncate table users, books, reviews, comments, review_likes, notifications,
                       popular_books, popular_reviews, outbox_events, processed_events,
                       dead_letter_events cascade
        """);
    nested = new TransactionTemplate(transactionManager);
    nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  @AfterEach
  void tearDown() {
    reset(reviewRepositoryPort);
    jdbc.execute(
        """
        truncate table users, books, reviews, comments, review_likes, notifications,
                       popular_books, popular_reviews, outbox_events, processed_events,
                       dead_letter_events cascade
        """);
  }

  @Test
  @DisplayName("좋아요 토글 중 다른 트랜잭션이 댓글 수를 올려도 두 카운트가 모두 남는다")
  void toggleLikeDoesNotOverwriteConcurrentCommentCount() {
    User author = newUser("작성자");
    User liker = newUser("좋아요");
    Book book =
        bookRepositoryPort.save(
            Book.create("제목", "저자", "소개", "출판사", LocalDate.of(2020, 1, 1), null, null));
    Review review = reviewRepositoryPort.save(Review.create(5, "내용", author, book));
    UUID reviewId = review.getId();

    // 리뷰를 읽은 직후, 좋아요 갱신 전에 댓글 수 증가가 별도 트랜잭션으로 커밋되는 상황
    doAnswer(
            invocation -> {
              Object loaded = invocation.callRealMethod();
              nested.executeWithoutResult(
                  status -> reviewRepositoryPort.increaseCommentCount(reviewId));
              return loaded;
            })
        .when(reviewRepositoryPort)
        .getByIdOrThrow(reviewId);

    reviewUseCase.toggleLike(reviewId, liker.getId());

    assertThat(
            jdbc.queryForObject(
                "select comment_count from reviews where id = ?", Integer.class, reviewId))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "select like_count from reviews where id = ?", Integer.class, reviewId))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("같은 좋아요를 두 요청이 동시에 토글하면 충돌한 요청은 현재 상태를 다시 읽는다")
  void concurrentOptimisticTogglesRetryFromCurrentState() throws Exception {
    User author = newUser("작성자");
    User liker = newUser("좋아요");
    Book book =
        bookRepositoryPort.save(
            Book.create("제목", "저자", "소개", "출판사", LocalDate.of(2020, 1, 1), null, null));
    UUID reviewId = reviewRepositoryPort.save(Review.create(5, "내용", author, book)).getId();
    reviewUseCase.toggleLike(reviewId, liker.getId());

    CountDownLatch readers = new CountDownLatch(2);
    AtomicInteger reads = new AtomicInteger();
    doAnswer(
            invocation -> {
              Object loaded = invocation.callRealMethod();
              if (reads.incrementAndGet() <= 2) {
                readers.countDown();
                assertThat(readers.await(5, TimeUnit.SECONDS)).isTrue();
              }
              return loaded;
            })
        .when(reviewRepositoryPort)
        .getByIdOrThrow(reviewId);

    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> reviewUseCase.toggleLike(reviewId, liker.getId()));
      var second = executor.submit(() -> reviewUseCase.toggleLike(reviewId, liker.getId()));
      assertThat(first.get(10, TimeUnit.SECONDS).liked())
          .isNotEqualTo(second.get(10, TimeUnit.SECONDS).liked());
    }

    assertThat(reads.get()).isGreaterThanOrEqualTo(3);
    assertThat(
            jdbc.queryForObject(
                "select like_count from reviews where id = ?", Integer.class, reviewId))
        .isEqualTo(1);
  }

  private User newUser(String nickname) {
    return userRepositoryPort.save(
        User.create(
            nickname,
            Email.to(nickname + "-" + UUID.randomUUID() + "@example.com"),
            Password.to("abcd1234!")));
  }
}
