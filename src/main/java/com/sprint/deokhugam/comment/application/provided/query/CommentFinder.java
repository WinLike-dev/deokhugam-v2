package com.sprint.deokhugam.comment.application.provided.query;

import com.sprint.deokhugam.comment.domain.Comment;
import java.util.List;
import java.util.UUID;

// R 기능
public interface CommentFinder {

  Comment findById(UUID commentId);

  Comment findByIdIncludingDeleted(UUID commentId);

  // 댓글 엔티티를 읽지 않고 리뷰 ID만 가져온다. 논리 삭제된 댓글도 찾는다
  UUID getReviewIdIncludingDeleted(UUID commentId);

  List<Comment> findAllByUserId(UUID userId);
}
