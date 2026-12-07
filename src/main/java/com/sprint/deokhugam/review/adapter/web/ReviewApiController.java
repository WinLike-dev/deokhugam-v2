package com.sprint.deokhugam.review.adapter.web;

import com.sprint.deokhugam.auth.domain.AuthPrincipal;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.review.adapter.web.dto.CreateReviewRequest;
import com.sprint.deokhugam.review.application.ReviewUseCase;
import com.sprint.deokhugam.review.application.dto.req.CreateReviewCommand;
import com.sprint.deokhugam.review.application.dto.req.ReviewSearchCondition;
import com.sprint.deokhugam.review.application.dto.req.UpdateReviewRequest;
import com.sprint.deokhugam.review.application.dto.res.ReviewLikeResponse;
import com.sprint.deokhugam.review.application.dto.res.ReviewResponse;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/reviews")
public class ReviewApiController {

  private final ReviewUseCase reviewUseCase;

  @PostMapping
  public ResponseEntity<ReviewResponse> create(
      @AuthenticationPrincipal AuthPrincipal principal,
      @RequestBody @Valid CreateReviewRequest request) {
    CreateReviewCommand command =
        new CreateReviewCommand(
            principal.userId(), request.bookId(), request.rating(), request.content());
    ReviewResponse response = reviewUseCase.createReview(command);

    return ResponseEntity.status(HttpStatus.CREATED).body(response);
  }

  @GetMapping("/{reviewId}")
  public ResponseEntity<ReviewResponse> getReviewDetail(
      @PathVariable UUID reviewId, @AuthenticationPrincipal AuthPrincipal principal) {
    UUID requestUserId = principal != null ? principal.userId() : null;
    return ResponseEntity.status(HttpStatus.OK)
        .body(reviewUseCase.getReviewDetail(reviewId, requestUserId));
  }

  @PatchMapping("/{reviewId}")
  public ResponseEntity<ReviewResponse> updateReview(
      @PathVariable UUID reviewId,
      @AuthenticationPrincipal AuthPrincipal principal,
      @RequestBody @Valid UpdateReviewRequest request) {
    return ResponseEntity.status(HttpStatus.OK)
        .body(
            reviewUseCase.updateReview(
                principal.userId(), reviewId, request.content(), request.rating()));
  }

  @GetMapping
  public ResponseEntity<CursorPageResponse<ReviewResponse>> searchReviews(
      @RequestParam(required = false) UUID userId,
      @RequestParam(required = false) UUID bookId,
      @RequestParam(required = false) String keyword,
      @RequestParam(defaultValue = "createdAt") String orderBy,
      @RequestParam(defaultValue = "DESC") String direction,
      @RequestParam(required = false) String cursor,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
          Instant after,
      @RequestParam(defaultValue = "50") int limit,
      @AuthenticationPrincipal AuthPrincipal principal) {

    ReviewSearchCondition condition =
        ReviewSearchCondition.toCondition(
            userId, bookId, keyword, orderBy, direction, cursor, after, limit);
    UUID requestUserId = principal != null ? principal.userId() : null;

    return ResponseEntity.status(HttpStatus.OK)
        .body(reviewUseCase.searchReviewsByPagination(condition, requestUserId));
  }

  @PostMapping("/{reviewId}/like")
  public ResponseEntity<ReviewLikeResponse> toggleLike(
      @PathVariable UUID reviewId, @AuthenticationPrincipal AuthPrincipal principal) {
    return ResponseEntity.status(HttpStatus.OK)
        .body(reviewUseCase.toggleLike(reviewId, principal.userId()));
  }

  @DeleteMapping("/{reviewId}")
  public ResponseEntity<Void> softDeleteReview(
      @PathVariable UUID reviewId, @AuthenticationPrincipal AuthPrincipal principal) {
    reviewUseCase.softDeleteReview(reviewId, principal.userId());
    return ResponseEntity.noContent().build();
  }

  @DeleteMapping("/{reviewId}/hard")
  public ResponseEntity<Void> hardDeleteReview(
      @PathVariable UUID reviewId, @AuthenticationPrincipal AuthPrincipal principal) {
    reviewUseCase.hardDeleteReview(reviewId, principal.userId());
    return ResponseEntity.noContent().build();
  }
}
