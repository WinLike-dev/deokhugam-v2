package com.sprint.deokhugam.auth.adapter.security;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sprint.deokhugam.auth.application.required.TokenProviderPort;
import com.sprint.deokhugam.auth.application.required.TokenStorePort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@WebMvcTest(
    controllers = SecurityConfigTest.ProbeController.class,
    properties = "app.security.permit-prometheus=false")
@Import({
  SecurityConfig.class,
  JwtAuthenticationFilter.class,
  JsonAuthenticationEntryPoint.class,
  JsonAccessDeniedHandler.class,
  SecurityConfigTest.ProbeController.class
})
class SecurityConfigTest {

  @Autowired private MockMvc mockMvc;
  @MockitoBean private TokenProviderPort tokenProviderPort;
  @MockitoBean private TokenStorePort tokenStorePort;

  @ParameterizedTest
  @CsvSource({
    "PATCH, /api/books/book-id",
    "DELETE, /api/books/book-id",
    "DELETE, /api/books/book-id/hard",
    "DELETE, /api/reviews/review-id/hard",
    "DELETE, /api/comments/comment-id/hard",
    "DELETE, /api/users/hard/user-id",
    "GET, /api/admin",
    "GET, /api/admin/jobs",
    "POST, /api/admin/jobs/rebuild",
    "PATCH, /api/admin/jobs/job-id",
    "PUT, /api/admin/settings",
    "DELETE, /api/admin/jobs/job-id",
    "GET, /actuator/prometheus"
  })
  @DisplayName("관리자 경로는 익명 401, USER 403, ADMIN 200을 반환한다")
  void adminEndpointsRequireAdmin(String method, String path) throws Exception {
    HttpMethod httpMethod = HttpMethod.valueOf(method);

    mockMvc
        .perform(request(httpMethod, path))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
    mockMvc
        .perform(request(httpMethod, path).with(user("reader").roles("USER")))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
    mockMvc
        .perform(request(httpMethod, path).with(user("admin").roles("ADMIN")))
        .andExpect(status().isOk());
  }

  @ParameterizedTest
  @CsvSource({
    "POST, /api/users",
    "POST, /api/auth/login",
    "POST, /api/auth/reissue",
    "GET, /api/books",
    "GET, /api/books/popular",
    "GET, /api/books/book-id",
    "GET, /api/reviews",
    "GET, /api/reviews/popular",
    "GET, /api/reviews/review-id",
    "GET, /api/comments",
    "GET, /api/users/power",
    "GET, /actuator/health",
    "GET, /actuator/info"
  })
  @DisplayName("공개 경로는 인증 없이 접근할 수 있다")
  void publicEndpointsAllowAnonymous(String method, String path) throws Exception {
    mockMvc.perform(request(HttpMethod.valueOf(method), path)).andExpect(status().isOk());
  }

  @ParameterizedTest
  @CsvSource({
    "GET, /api/books/info",
    "POST, /api/books",
    "POST, /api/books/isbn/ocr",
    "POST, /api/reviews",
    "POST, /api/reviews/review-id/like",
    "PATCH, /api/reviews/review-id",
    "DELETE, /api/reviews/review-id",
    "POST, /api/comments",
    "PATCH, /api/comments/comment-id",
    "DELETE, /api/comments/comment-id",
    "GET, /api/users/user-id",
    "PATCH, /api/users/user-id",
    "DELETE, /api/users/user-id",
    "GET, /api/notifications",
    "PATCH, /api/notifications/notification-id",
    "PATCH, /api/notifications/read-all",
    "POST, /api/auth/logout"
  })
  @DisplayName("일반 보호 경로와 도서 외부 조회는 USER와 ADMIN 모두 접근할 수 있다")
  void authenticatedEndpointsRequireLogin(String method, String path) throws Exception {
    HttpMethod httpMethod = HttpMethod.valueOf(method);

    mockMvc
        .perform(request(httpMethod, path))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
    mockMvc
        .perform(request(httpMethod, path).with(user("reader").roles("USER")))
        .andExpect(status().isOk());
    mockMvc
        .perform(request(httpMethod, path).with(user("admin").roles("ADMIN")))
        .andExpect(status().isOk());
  }

  // 실제 업무 처리 없이 보안 필터의 경로·메서드별 판정만 확인한다
  @RestController
  @TestComponent
  static class ProbeController {

    @RequestMapping({"/api/**", "/actuator/**"})
    String probe() {
      return "ok";
    }
  }
}
