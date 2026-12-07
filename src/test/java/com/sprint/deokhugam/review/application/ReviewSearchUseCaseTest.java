package com.sprint.deokhugam.review.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.common.cache.CacheTransactions;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import com.sprint.deokhugam.common.lock.LockTemplate;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.review.application.dto.req.ReviewSearchCondition;
import com.sprint.deokhugam.review.application.dto.res.ReviewResponse;
import com.sprint.deokhugam.review.application.required.ReviewLikeQueryPort;
import com.sprint.deokhugam.review.application.required.ReviewQueryPort;
import com.sprint.deokhugam.review.application.required.ReviewSearchPort;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.support.LockTestSupport;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.Password;
import com.sprint.deokhugam.user.domain.User;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class ReviewSearchUseCaseTest {
  @Mock ReviewLikeQueryPort reviewLikeQueryPort;
  @Mock ReviewQueryPort reviewQueryPort;
  @Mock ReviewSearchPort reviewSearchPort;
  @Spy CacheTransactions cacheTransactions = new CacheTransactions();
  @Spy LockTemplate lockTemplate = LockTestSupport.pessimistic();
  @InjectMocks ReviewApplicationService service;

  @Test
  void 리뷰_커서기반목록조회는_검색포트_결과에_좋아요_여부를_채운다() {
    // given
    UUID requestUserId = UUID.randomUUID();
    UUID likedId = UUID.randomUUID();
    UUID otherId = UUID.randomUUID();
    ReviewSearchCondition condition =
        new ReviewSearchCondition(null, null, null, "createdAt", "DESC", null, null, 10);
    CursorPageResponse<ReviewResponse> page =
        new CursorPageResponse<>(
            List.of(response(likedId), response(otherId)),
            "2026-10-23T00:00:00Z",
            Instant.parse("2026-10-23T00:00:00Z"),
            2,
            5,
            true);
    when(reviewSearchPort.search(condition)).thenReturn(page);
    when(reviewLikeQueryPort.findReviewLikeIdsByRequestId(List.of(likedId, otherId), requestUserId))
        .thenReturn(List.of(likedId));

    // when
    CursorPageResponse<ReviewResponse> result =
        service.searchReviewsByPagination(condition, requestUserId);

    // then
    assertThat(result.content()).extracting(ReviewResponse::likedByMe).containsExactly(true, false);
    assertThat(result.nextCursor()).isEqualTo(page.nextCursor());
    assertThat(result.nextAfter()).isEqualTo(page.nextAfter());
    assertThat(result.totalElements()).isEqualTo(5);
    assertThat(result.hasNext()).isTrue();
    verifyNoInteractions(reviewQueryPort);
  }

  @Test
  void 비로그인_사용자나_빈_목록은_좋아요를_조회하지_않는다() {
    ReviewSearchCondition condition =
        new ReviewSearchCondition(null, null, null, "createdAt", "DESC", null, null, 10);
    CursorPageResponse<ReviewResponse> page =
        new CursorPageResponse<>(List.of(response(UUID.randomUUID())), null, null, 1, 1, false);
    CursorPageResponse<ReviewResponse> empty =
        new CursorPageResponse<>(List.of(), null, null, 0, 0, false);
    when(reviewSearchPort.search(condition)).thenReturn(page, empty);

    assertThat(service.searchReviewsByPagination(condition, null)).isSameAs(page);
    assertThat(service.searchReviewsByPagination(condition, UUID.randomUUID())).isSameAs(empty);
    verifyNoInteractions(reviewLikeQueryPort);
  }

  private ReviewResponse response(UUID reviewId) {
    return new ReviewResponse(
        reviewId,
        UUID.randomUUID(),
        "책",
        null,
        UUID.randomUUID(),
        "작성자",
        "좋아요",
        4,
        0,
        0,
        false,
        Instant.parse("2026-10-23T00:00:00Z"),
        Instant.parse("2026-10-23T00:00:00Z"));
  }

  @Test
  void 잘못된_정렬조건이나_커서는_검색포트를_호출하기_전에_400으로_막는다() {
    UUID requestUserId = UUID.randomUUID();
    ReviewSearchCondition condition =
        new ReviewSearchCondition(null, null, null, "author", "DESC", null, null, 10);

    assertThatThrownBy(() -> service.searchReviewsByPagination(condition, requestUserId))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(CommonErrorCode.INVALID_INPUT);
    verifyNoInteractions(reviewSearchPort);
  }

  @ParameterizedTest
  @MethodSource("invalidConditions")
  void 입력검증_실패는_검색포트를_호출하지_않는다(ReviewSearchCondition condition) {
    assertThatThrownBy(() -> service.searchReviewsByPagination(condition, UUID.randomUUID()))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(CommonErrorCode.INVALID_INPUT);
    verifyNoInteractions(reviewSearchPort);
  }

  static List<Arguments> invalidConditions() {
    Instant after = Instant.parse("2026-10-23T00:00:00Z");
    return List.of(
        Arguments.of(
            new ReviewSearchCondition(null, null, null, "createdAt", "UP", null, null, 10)),
        Arguments.of(
            new ReviewSearchCondition(null, null, null, "createdAt", "DESC", null, null, 0)),
        Arguments.of(
            new ReviewSearchCondition(null, null, null, "createdAt", "DESC", null, null, 101)),
        Arguments.of(
            new ReviewSearchCondition(
                null, null, null, "createdAt", "DESC", "2026-10-23", null, 10)),
        Arguments.of(
            new ReviewSearchCondition(null, null, null, "createdAt", "DESC", "잘못된날짜", after, 10)),
        Arguments.of(
            new ReviewSearchCondition(null, null, null, "rating", "DESC", "높음", after, 10)),
        Arguments.of(
            new ReviewSearchCondition(null, null, null, "relevance", "DESC", "높음", after, 10)));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void 상세조회는_요청_사용자의_좋아요_상태를_반영한다(boolean likedByMe) {
    // given
    UUID reviewId = UUID.randomUUID();
    UUID requestUserId = UUID.randomUUID();
    User user = User.create("작성자", Email.to("author@example.com"), Password.to("password"));
    Book book = Book.create("책", "저자", null, null, null, null, null);
    Review review = Review.create(4, "상세 내용", user, book);
    ReflectionTestUtils.setField(review, "id", reviewId);
    when(reviewQueryPort.getByIdOrThrow(reviewId)).thenReturn(review);
    when(reviewLikeQueryPort.isLikedBy(reviewId, requestUserId)).thenReturn(likedByMe);

    // when
    ReviewResponse result = service.getReviewDetail(reviewId, requestUserId);

    // then
    assertThat(result.id()).isEqualTo(reviewId);
    assertThat(result.content()).isEqualTo("상세 내용");
    assertThat(result.likedByMe()).isEqualTo(likedByMe);
    verify(reviewLikeQueryPort, never()).findReviewLikeIdsByRequestId(null, requestUserId);
  }
}
