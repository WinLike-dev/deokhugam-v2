package com.sprint.deokhugam.review;

import static org.assertj.core.api.Assertions.assertThat;

import com.sprint.deokhugam.book.application.provided.command.BookRemover;
import com.sprint.deokhugam.book.application.required.BookRepositoryPort;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.notification.adapter.persistence.NotificationJpaRepository;
import com.sprint.deokhugam.notification.domain.Notification;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

// 알림이 달린 리뷰·도서를 실제 PostgreSQL FK로 하드 삭제한다
@SpringBootTest
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
class ReviewHardDeleteNotificationIntegrationTest {

  @Autowired ReviewUseCase reviewUseCase;
  @Autowired BookRemover bookRemover;
  @Autowired UserRepositoryPort userRepositoryPort;
  @Autowired BookRepositoryPort bookRepositoryPort;
  @Autowired ReviewRepositoryPort reviewRepositoryPort;
  @Autowired NotificationJpaRepository notifications;
  @Autowired JdbcTemplate jdbc;

  @BeforeEach
  void setUp() {
    clean();
  }

  @AfterEach
  void tearDown() {
    clean();
  }

  private void clean() {
    jdbc.execute(
        """
        truncate table users, books, reviews, comments, review_likes, notifications,
                       popular_books, popular_reviews, outbox_events, processed_events,
                       dead_letter_events cascade
        """);
  }

  @Test
  @DisplayName("알림이 달린 리뷰도 하드 삭제하면 알림 FK에 막히지 않는다")
  void hardDeletesReviewWithNotification() {
    User author = newUser("작성자");
    User actor = newUser("행위자");
    Book book = newBook();
    book.addReview(5);
    bookRepositoryPort.save(book);
    Review review = reviewRepositoryPort.save(Review.create(5, "내용", author, book));
    notifications.save(
        Notification.createLike(author, review, review.getContent(), actor.getNickname()));
    assertThat(notifications.count()).isEqualTo(1);

    reviewUseCase.hardDeleteReview(review.getId(), author.getId());

    assertThat(notifications.count()).isZero();
    assertThat(reviewRepositoryPort.getByIdIncludingDeleted(review.getId())).isEmpty();
  }

  @Test
  @DisplayName("알림이 달린 리뷰가 있는 도서도 하드 삭제하면 FK에 막히지 않는다")
  void hardDeletesBookWithNotification() {
    User author = newUser("작성자");
    User actor = newUser("행위자");
    Book book = newBook();
    Review review = reviewRepositoryPort.save(Review.create(5, "내용", author, book));
    notifications.save(
        Notification.createLike(author, review, review.getContent(), actor.getNickname()));

    bookRemover.hardDelete(book.getId());

    assertThat(bookRepositoryPort.findById(book.getId())).isEmpty();
    assertThat(reviewRepositoryPort.getByIdIncludingDeleted(review.getId())).isEmpty();
    assertThat(notifications.count()).isZero();
  }

  private User newUser(String nickname) {
    return userRepositoryPort.save(
        User.create(
            nickname,
            Email.to(nickname + "-" + UUID.randomUUID() + "@example.com"),
            Password.to("abcd1234!")));
  }

  private Book newBook() {
    return bookRepositoryPort.save(
        Book.create("제목", "저자", "소개", "출판사", LocalDate.of(2020, 1, 1), null, null));
  }
}
