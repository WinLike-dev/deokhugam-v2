package com.sprint.deokhugam.review.adapter.web;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sprint.deokhugam.common.exception.GlobalExceptionHandler;
import com.sprint.deokhugam.review.application.ReviewUseCase;
import com.sprint.deokhugam.support.SecurityTestHelper;
import com.sprint.deokhugam.user.domain.Role;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

// 단위테스트용
class ReviewApiControllerTest {
  private final ReviewUseCase service = mock(ReviewUseCase.class);

  private final MockMvc mockMvc =
      MockMvcBuilders.standaloneSetup(new ReviewApiController(service))
          .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
          .setControllerAdvice(new GlobalExceptionHandler())
          .build();

  @AfterEach
  void tearDown() {
    SecurityTestHelper.clearContext();
  }

  // 평점 범위 검증
  @Test
  void 잘못된_평점_실패() throws Exception {
    SecurityTestHelper.setPrincipal(UUID.randomUUID(), Role.USER);
    mockMvc
        .perform(
            post("/api/reviews")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {
                      "bookId": "00000000-0000-0000-0000-000000000002",
                      "rating": 0,
                      "content": ""
                    }
                    """))
        .andExpect(jsonPath("$.details.rating").exists())
        .andExpect(status().isBadRequest());

    verifyNoInteractions(service);
  }
}
