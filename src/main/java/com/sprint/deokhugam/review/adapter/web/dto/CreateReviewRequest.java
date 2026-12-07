package com.sprint.deokhugam.review.adapter.web.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record CreateReviewRequest(
    @NotNull(message = "책 아이디는 필수입니다.") UUID bookId,
    @Min(value = 1, message = "별점은 1이상이어야합니다.") @Max(value = 5, message = "별점은 5이하여야합니다.")
        int rating,
    @NotNull(message = "내용을 채워야합니다.") @Size(max = 200, message = "200자 이하로 작성해주십시오.")
        String content) {}
