package com.sprint.deokhugam.comment.adapter.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record CommentCreateWebRequest(
    @NotNull(message = "리뷰 ID는 필수입니다.") UUID reviewId,
    @NotBlank(message = "댓글 내용은 공백일 수 없습니다.")
        @Size(min = 1, max = 1000, message = "댓글 내용은 1자 이상 1000자 이하여야 합니다.")
        String content) {}
