package com.sprint.deokhugam.review.adapter.search;

import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.common.search.SearchExecutor;
import com.sprint.deokhugam.review.adapter.persistence.QuerydslReviewSearchAdapter;
import com.sprint.deokhugam.review.application.dto.req.ReviewSearchCondition;
import com.sprint.deokhugam.review.application.dto.res.ReviewResponse;
import com.sprint.deokhugam.review.application.required.ReviewSearchPort;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

// 설정된 엔진으로 보내고 ES 장애 시 QueryDSL로 자동 대체한다
@Primary
@Component
@RequiredArgsConstructor
public class RoutingReviewSearchAdapter implements ReviewSearchPort {

  private static final String TARGET = "reviews";

  private final ElasticsearchReviewSearchAdapter elasticsearchAdapter;
  private final QuerydslReviewSearchAdapter querydslAdapter;
  private final SearchExecutor searchExecutor;

  @Override
  public CursorPageResponse<ReviewResponse> search(ReviewSearchCondition condition) {
    return searchExecutor.execute(
        TARGET,
        () -> elasticsearchAdapter.search(condition),
        () -> querydslAdapter.search(condition));
  }
}
