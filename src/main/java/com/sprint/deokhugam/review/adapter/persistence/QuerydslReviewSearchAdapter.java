package com.sprint.deokhugam.review.adapter.persistence;

import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.review.application.dto.req.ReviewSearchCondition;
import com.sprint.deokhugam.review.application.dto.res.ReviewResponse;
import com.sprint.deokhugam.review.application.required.ReviewQueryPort;
import com.sprint.deokhugam.review.application.required.ReviewSearchPort;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

// QueryDSL 리뷰 검색. ES를 쓰지 않거나 장애로 대체할 때도 이 경로가 응답을 만든다
@Repository
@RequiredArgsConstructor
public class QuerydslReviewSearchAdapter implements ReviewSearchPort {

  private final ReviewQueryPort reviewQueryPort;

  @Override
  @Transactional(readOnly = true)
  public CursorPageResponse<ReviewResponse> search(ReviewSearchCondition condition) {
    List<ReviewResponse> rows =
        reviewQueryPort.search(condition).stream()
            .map(review -> ReviewResponse.of(review, false))
            .toList();
    long totalElements = reviewQueryPort.count(condition);
    return CursorPageResponse.of(
        rows,
        condition.limit(),
        response -> cursorOf(response, condition),
        ReviewResponse::createdAt,
        totalElements);
  }

  // relevance는 QueryDSL에 점수가 없어 createdAt 정렬로 대체한다. 커서는 Double로 읽히는 값만 내려준다
  private Object cursorOf(ReviewResponse response, ReviewSearchCondition condition) {
    String orderBy = condition.orderBy() == null ? "createdAt" : condition.orderBy();
    return switch (orderBy) {
      case "rating" -> response.rating();
      case "relevance" -> 0.0;
      default -> response.createdAt();
    };
  }
}
