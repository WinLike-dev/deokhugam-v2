package com.sprint.deokhugam.review.application;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sprint.deokhugam.book.adapter.persistence.BookJpaRepository;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.review.application.dto.req.CreateReviewCommand;
import com.sprint.deokhugam.review.application.dto.res.ReviewResponse;
import com.sprint.deokhugam.review.application.provided.query.ReviewFinder;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.review.domain.exception.ReviewErrorCode;
import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import com.sprint.deokhugam.user.adapter.persistence.UserJpaRepository;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.Password;
import com.sprint.deokhugam.user.domain.User;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

// 통합테스트. 리뷰 쓰기는 LockTemplate이 새 트랜잭션을 열어서 픽스처를 먼저 커밋해 둔다
@SpringBootTest
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
class ReviewApplicationServiceTest {
  @Autowired ReviewUseCase reviewUseCase;
  @Autowired ReviewFinder reviewFinder;
  @Autowired UserJpaRepository users;
  @Autowired BookJpaRepository books;
  @Autowired TransactionTemplate transaction;
  @Autowired JdbcTemplate jdbc;

  private User user;
  private Book book;

  @BeforeEach
  void setUp() {
    user =
        users.save(
            User.create(
                "tester", Email.to(UUID.randomUUID() + "@test.com"), Password.to("test-password")));
    book = books.save(Book.create("제목", "저자", "소개", "출판사", LocalDate.of(2020, 1, 1), null, null));
  }

  @AfterEach
  void tearDown() {
    jdbc.execute("truncate table users, books cascade");
  }

  @Test
  void 리뷰_디비_정상저장확인() {
    ReviewResponse saved =
        reviewUseCase.createReview(new CreateReviewCommand(user.getId(), book.getId(), 3, "성공"));

    Review found = transaction.execute(status -> fetch(saved.id()));

    assertThat(found.getRating()).isEqualTo(3);
    assertThat(found.getContent()).isEqualTo("성공");
    assertThat(found.getUser().getId()).isEqualTo(user.getId());
    assertThat(found.getBook().getId()).isEqualTo(book.getId());

    // 리뷰가 달리면 도서 집계도 같은 트랜잭션에서 바뀐다
    Book foundBook = books.findById(book.getId()).orElseThrow();
    assertThat(foundBook.getReviewCount()).isEqualTo(1);
    assertThat(foundBook.getRating()).isEqualTo(3.0);
  }

  @Test
  void 리뷰_디비_중복저장_실패확인() {
    reviewUseCase.createReview(new CreateReviewCommand(user.getId(), book.getId(), 3, "성공"));

    assertThat(
            assertThrows(
                    BusinessException.class,
                    () ->
                        reviewUseCase.createReview(
                            new CreateReviewCommand(user.getId(), book.getId(), 4, "중복 리뷰")))
                .getErrorCode())
        .isEqualTo(ReviewErrorCode.ALREADY_EXISTS);
    assertThat(books.findById(book.getId()).orElseThrow().getReviewCount()).isEqualTo(1);
  }

  @Test
  void 리뷰_디비_정상업데이트확인() {
    ReviewResponse saved =
        reviewUseCase.createReview(new CreateReviewCommand(user.getId(), book.getId(), 3, "성공"));
    UUID reviewId = saved.id();

    reviewUseCase.updateReview(user.getId(), reviewId, "", 1);

    Review found = transaction.execute(status -> fetch(reviewId));

    assertThat(found.getId()).isEqualTo(reviewId);
    assertThat(found.getContent()).isEmpty();
    assertThat(found.getRating()).isEqualTo(1);
    assertThat(books.findById(book.getId()).orElseThrow().getRatingSum()).isEqualTo(1);
  }

  private Review fetch(UUID reviewId) {
    Review review = reviewFinder.getByIdOrThrow(reviewId);
    review.getUser().getId();
    review.getBook().getId();
    return review;
  }
}
