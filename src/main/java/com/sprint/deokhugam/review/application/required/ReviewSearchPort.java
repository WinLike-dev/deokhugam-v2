package com.sprint.deokhugam.review.application.required;

import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.review.application.dto.req.ReviewSearchCondition;
import com.sprint.deokhugam.review.application.dto.res.ReviewResponse;

// 리뷰 목록 검색. likedByMe는 false로 두고 서비스가 DB 좋아요로 채운다
public interface ReviewSearchPort {

  CursorPageResponse<ReviewResponse> search(ReviewSearchCondition condition);
}
