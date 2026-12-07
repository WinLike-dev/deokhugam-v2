package com.sprint.deokhugam.comment.application.provided;

import com.sprint.deokhugam.comment.application.dto.CommentCreateRequest;
import com.sprint.deokhugam.comment.application.dto.CommentDto;
import com.sprint.deokhugam.comment.application.dto.CommentSearchCondition;
import com.sprint.deokhugam.comment.application.dto.CommentUpdateRequest;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import java.util.List;
import java.util.UUID;

// API Swagger를 기반
public interface CommentUseCase {

  CommentDto create(CommentCreateRequest createRequest);

  CommentDto update(UUID commentId, UUID requestUserId, CommentUpdateRequest updateRequest);

  void softDelete(UUID commentId, UUID userId);

  void hardDelete(UUID commentId, UUID userId);

  default void hardDelete(UUID commentId, UUID userId, boolean isAdmin) {
    hardDelete(commentId, userId);
  }

  void deleteCommentsByUser(UUID userId);

  void deleteCommentsByReviews(List<UUID> reviewIds);

  CursorPageResponse<CommentDto> searchCommentsByPagination(CommentSearchCondition condition);
}
