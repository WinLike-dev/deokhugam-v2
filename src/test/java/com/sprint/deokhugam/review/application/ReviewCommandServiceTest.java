package com.sprint.deokhugam.review.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.sprint.deokhugam.book.application.provided.command.BookReviewStatsCommand;
import com.sprint.deokhugam.book.application.provided.query.BookFinder;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.comment.application.CommentCommandService;
import com.sprint.deokhugam.comment.application.provided.CommentUseCase;
import com.sprint.deokhugam.common.cache.CacheInvalidation;
import com.sprint.deokhugam.common.cache.CacheTransactions;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.outbox.DomainEventPublisher;
import com.sprint.deokhugam.review.application.dto.req.CreateReviewCommand;
import com.sprint.deokhugam.review.application.dto.res.ReviewResponse;
import com.sprint.deokhugam.review.application.required.ReviewLikeQueryPort;
import com.sprint.deokhugam.review.application.required.ReviewLikeRepositoryPort;
import com.sprint.deokhugam.review.application.required.ReviewQueryPort;
import com.sprint.deokhugam.review.application.required.ReviewRepositoryPort;
import com.sprint.deokhugam.review.application.required.ReviewSearchPort;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.review.domain.exception.ReviewErrorCode;
import com.sprint.deokhugam.support.LockTestSupport;
import com.sprint.deokhugam.user.application.provided.query.UserFinder;
import com.sprint.deokhugam.user.domain.User;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

// 단위테스트 용
@Slf4j
class ReviewCommandServiceTest {

  private ReviewRepositoryPort reviewRepositoryPort;
  private ReviewLikeRepositoryPort reviewLikeRepositoryPort;
  private CommentCommandService commentCommandService;
  private BookReviewStatsCommand bookReviewStatsCommand;
  private ReviewCleanupService reviewCleanupService;
  private ReviewApplicationService reviewApplicationService;
  private UUID userId;
  private UUID bookId;
  private Book book;
  private Review review;

  @BeforeEach
  void setUp() {
    reviewRepositoryPort = mock(ReviewRepositoryPort.class);
    bookReviewStatsCommand = mock(BookReviewStatsCommand.class);
    commentCommandService = mock(CommentCommandService.class);
    reviewLikeRepositoryPort = mock(ReviewLikeRepositoryPort.class);
    reviewCleanupService =
        new ReviewCleanupService(
            reviewRepositoryPort,
            reviewLikeRepositoryPort,
            commentCommandService,
            mock(DomainEventPublisher.class),
            mock(CacheInvalidation.class));

    BookFinder bookFinder = mock(BookFinder.class);
    UserFinder userFinder = mock(UserFinder.class);
    reviewApplicationService =
        new ReviewApplicationService(
            mock(ReviewLikeQueryPort.class),
            reviewLikeRepositoryPort,
            mock(ReviewQueryPort.class),
            reviewRepositoryPort,
            mock(ReviewSearchPort.class),
            new CacheTransactions(),
            mock(CacheInvalidation.class),
            mock(CommentUseCase.class),
            bookReviewStatsCommand,
            bookFinder,
            userFinder,
            mock(DomainEventPublisher.class),
            LockTestSupport.pessimistic());

    userId = UUID.randomUUID();
    bookId = UUID.randomUUID();
    User user = mock(User.class);
    book = mock(Book.class);
    when(user.getId()).thenReturn(userId);
    when(book.getId()).thenReturn(bookId);
    when(userFinder.findByIdOrThrow(userId)).thenReturn(user);
    when(bookFinder.findById(bookId)).thenReturn(book);
    review = Review.create(5, "굳", user, book);
    org.springframework.test.util.ReflectionTestUtils.setField(review, "id", UUID.randomUUID());
  }

  @Test
  void 리뷰저장_호출확인() {
    // given
    when(reviewRepositoryPort.save(any(Review.class)))
        .thenAnswer(
            invocation -> {
              Review saved = invocation.getArgument(0);
              org.springframework.test.util.ReflectionTestUtils.setField(
                  saved, "id", UUID.randomUUID());
              return saved;
            });

    // when
    ReviewResponse savedReview =
        reviewApplicationService.createReview(new CreateReviewCommand(userId, bookId, 5, "굳"));

    // then
    assertThat(savedReview.content()).isEqualTo(review.getContent());
    assertThat(savedReview.rating()).isEqualTo(5);
    verify(reviewRepositoryPort).existsByUserIdAndBookId(userId, bookId);
    verify(reviewRepositoryPort).save(any(Review.class));
    verify(bookReviewStatsCommand).addReview(book, 5);
  }

  @Test
  void 유저와도서가_중복된아이가있으면_실행안함() {
    // given
    when(reviewRepositoryPort.existsByUserIdAndBookId(userId, bookId)).thenReturn(true);

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class,
            () ->
                reviewApplicationService.createReview(
                    new CreateReviewCommand(userId, bookId, 5, "굳")));

    // then
    assertThat(exception.getErrorCode()).isEqualTo(ReviewErrorCode.ALREADY_EXISTS);
    verify(reviewRepositoryPort, never()).save(any(Review.class));
    verify(bookReviewStatsCommand, never()).addReview(book, 5);
  }

  @Test
  void 리뷰_수정_정상동작확인() {
    // given
    UUID reviewId = UUID.randomUUID();
    when(reviewRepositoryPort.findBookIdById(reviewId)).thenReturn(Optional.of(bookId));
    when(reviewRepositoryPort.getByIdForUpdateOrThrow(reviewId)).thenReturn(review);
    log.info("리뷰 id - {}, 리뷰 내용 - {}", review.getId(), review.getContent());

    // when
    ReviewResponse updated = reviewApplicationService.updateReview(userId, reviewId, "수정한 내용", 4);

    // then
    assertThat(review.getContent()).isEqualTo("수정한 내용");
    assertThat(updated.content()).isEqualTo("수정한 내용");
    assertThat(updated.rating()).isEqualTo(4);
    verify(reviewRepositoryPort).getByIdForUpdateOrThrow(reviewId);
    verify(bookReviewStatsCommand).changeReviewRating(book, 5, 4);
  }

  @Test
  void 리뷰_주인작성자_아니면실패() {
    // given
    UUID reviewId = UUID.randomUUID();
    when(reviewRepositoryPort.findBookIdById(reviewId)).thenReturn(Optional.of(bookId));
    when(reviewRepositoryPort.getByIdForUpdateOrThrow(reviewId)).thenReturn(review);

    // when
    BusinessException exception =
        assertThrows(
            BusinessException.class,
            () -> reviewApplicationService.updateReview(UUID.randomUUID(), reviewId, "수정한 내용", 4));

    // then
    assertThat(exception.getErrorCode()).isEqualTo(ReviewErrorCode.FORBIDDEN);
    assertThat(review.getContent()).isEqualTo("굳");
    assertThat(review.getRating()).isEqualTo(5);
    verify(bookReviewStatsCommand, never()).changeReviewRating(book, 5, 4);
  }

  @Test
  void 도서_물리삭제_리뷰정리_좋아요_댓글_리뷰순서로지운다() {
    // given
    List<UUID> reviewIds = List.of(UUID.randomUUID(), UUID.randomUUID());
    when(reviewRepositoryPort.lockIdsByBookId(bookId)).thenReturn(reviewIds);
    when(reviewRepositoryPort.deleteAllByIds(reviewIds)).thenReturn(2L);

    // when
    long deleted = reviewCleanupService.deleteReviewsWithRelatedDataByBook(book);

    // then
    assertThat(deleted).isEqualTo(2L);
    InOrder inOrder =
        inOrder(reviewLikeRepositoryPort, commentCommandService, reviewRepositoryPort);
    inOrder.verify(reviewLikeRepositoryPort).deleteAllByReviewIds(reviewIds);
    inOrder.verify(commentCommandService).deleteAllByReviewIds(reviewIds);
    inOrder.verify(reviewRepositoryPort).deleteAllByIds(reviewIds);
  }

  @Test
  void 도서_물리삭제_리뷰가없으면_아무것도지우지않는다() {
    // given
    when(reviewRepositoryPort.lockIdsByBookId(bookId)).thenReturn(List.of());

    // when
    long deleted = reviewCleanupService.deleteReviewsWithRelatedDataByBook(book);

    // then
    assertThat(deleted).isZero();
    verify(reviewLikeRepositoryPort, never()).deleteAllByReviewIds(List.of());
    verify(commentCommandService, never()).deleteAllByReviewIds(List.of());
    verify(reviewRepositoryPort, never()).deleteAllByIds(List.of());
  }

  @Test
  void 탈퇴_사용자의_리뷰는_관련_데이터부터_삭제한다() {
    // given
    List<UUID> reviewIds = List.of(UUID.randomUUID());
    when(reviewRepositoryPort.lockIdsByUserId(userId)).thenReturn(reviewIds);
    when(reviewRepositoryPort.deleteAllByIds(reviewIds)).thenReturn(1L);

    // when
    long deleted = reviewCleanupService.deleteReviewsWithRelatedDataByUserId(userId);

    // then
    assertThat(deleted).isEqualTo(1L);
    InOrder order = inOrder(commentCommandService, reviewLikeRepositoryPort, reviewRepositoryPort);
    order.verify(commentCommandService).deleteAllByReviewIds(reviewIds);
    order.verify(reviewLikeRepositoryPort).deleteAllByReviewIds(reviewIds);
    order.verify(reviewRepositoryPort).deleteAllByIds(reviewIds);
  }

  @Test
  void 탈퇴_사용자의_리뷰가_없으면_관련_데이터를_삭제하지_않는다() {
    // given
    when(reviewRepositoryPort.lockIdsByUserId(userId)).thenReturn(List.of());

    // when
    long deleted = reviewCleanupService.deleteReviewsWithRelatedDataByUserId(userId);

    // then
    assertThat(deleted).isZero();
    verifyNoInteractions(commentCommandService, reviewLikeRepositoryPort);
    verify(reviewRepositoryPort, never()).deleteAllByIds(any());
  }

  @Test
  void 탈퇴_사용자_댓글_정리가_실패하면_후속_삭제를_중단하고_예외를_전달한다() {
    // given
    List<UUID> reviewIds = List.of(UUID.randomUUID());
    RuntimeException failure = new IllegalStateException("댓글 정리 실패");
    when(reviewRepositoryPort.lockIdsByUserId(userId)).thenReturn(reviewIds);
    doThrow(failure).when(commentCommandService).deleteAllByReviewIds(reviewIds);

    // when
    RuntimeException exception =
        assertThrows(
            RuntimeException.class,
            () -> reviewCleanupService.deleteReviewsWithRelatedDataByUserId(userId));

    // then
    assertThat(exception).isSameAs(failure);
    verifyNoInteractions(reviewLikeRepositoryPort);
    verify(reviewRepositoryPort, never()).deleteAllByIds(any());
  }
}
