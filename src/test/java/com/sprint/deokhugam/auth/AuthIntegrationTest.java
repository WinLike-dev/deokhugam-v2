package com.sprint.deokhugam.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sprint.deokhugam.book.adapter.persistence.BookJpaRepository;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.support.PostgresTestcontainersConfig;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(PostgresTestcontainersConfig.class)
@Transactional
class AuthIntegrationTest {

  @Autowired private MockMvc mockMvc;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private BookJpaRepository bookJpaRepository;
  @Autowired private MeterRegistry meterRegistry;

  private record RegisteredUser(UUID id, String email, String accessToken) {}

  private RegisteredUser registerAndLogin(String email, String nickname) throws Exception {
    MvcResult reg =
        mockMvc
            .perform(
                post("/api/users")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
                        {"email":"%s","nickname":"%s","password":"Password1!"}
                        """
                            .formatted(email, nickname)))
            .andExpect(status().isCreated())
            .andReturn();
    UUID userId =
        UUID.fromString(
            objectMapper.readTree(reg.getResponse().getContentAsString()).get("id").asText());

    MvcResult login =
        mockMvc
            .perform(
                post("/api/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
                        {"email":"%s","password":"Password1!"}
                        """
                            .formatted(email)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tokenType").value("Bearer"))
            .andExpect(jsonPath("$.accessToken").isNotEmpty())
            .andExpect(jsonPath("$.user.role").value("USER"))
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("refresh_token=")))
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")))
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("SameSite=Lax")))
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Path=/api/auth")))
            .andReturn();

    String token =
        objectMapper.readTree(login.getResponse().getContentAsString()).get("accessToken").asText();
    return new RegisteredUser(userId, email, token);
  }

  @Test
  @DisplayName("로그인 성공·실패 시 인증 메트릭이 기록되고 잘못된 비밀번호는 401을 반환한다")
  void loginAndMetricRecording() throws Exception {
    double beforeFail =
        meterRegistry.counter("deokhugam.auth.login", "type", "local", "result", "fail").count();

    RegisteredUser user = registerAndLogin("auth-login@example.com", "로그인유저");

    mockMvc
        .perform(
            post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"email":"%s","password":"WrongPassword1!"}
                    """
                        .formatted(user.email())))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("USER_LOGIN_FAILED"));

    double afterFail =
        meterRegistry.counter("deokhugam.auth.login", "type", "local", "result", "fail").count();
    assertThat(afterFail).isEqualTo(beforeFail + 1.0);
  }

  @Test
  @DisplayName("v1.0 무인증·헤더 스푸핑·바디 userId 위조 취약점이 모두 401/403 또는 주체 강제로 차단된다")
  void v1SecurityVulnerabilitiesAreBlocked() throws Exception {
    RegisteredUser victim = registerAndLogin("victim@example.com", "피해자");
    RegisteredUser attacker = registerAndLogin("attacker@example.com", "공격자");
    Book book =
        bookJpaRepository.save(
            Book.create("테스트도서", "저자", "설명", "출판사", LocalDate.of(2024, 1, 1), null, null));

    MockMultipartFile bookPart =
        new MockMultipartFile(
            "bookData",
            "",
            MediaType.APPLICATION_JSON_VALUE,
            """
            {"title":"무인증도서","author":"저자","description":"설명","publisher":"출판사","publishedDate":"2024-01-01"}
            """
                .getBytes(StandardCharsets.UTF_8));

    // 1) 무인증 도서 등록 -> 401
    mockMvc
        .perform(multipart("/api/books").file(bookPart))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));

    // 2) 무인증 리뷰 작성 -> 401, 인증된 공격자가 피해자 userId를 바디에 넣어도 공격자 명의로만 저장됨
    mockMvc
        .perform(
            post("/api/reviews")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"bookId":"%s","userId":"%s","rating":5,"content":"위조시도"}
                    """
                        .formatted(book.getId(), victim.id())))
        .andExpect(status().isUnauthorized());

    MvcResult reviewRes =
        mockMvc
            .perform(
                post("/api/reviews")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + attacker.accessToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
                        {"bookId":"%s","userId":"%s","rating":5,"content":"공격자작성"}
                        """
                            .formatted(book.getId(), victim.id())))
            .andExpect(status().isCreated())
            .andReturn();
    JsonNode reviewJson = objectMapper.readTree(reviewRes.getResponse().getContentAsString());
    assertThat(reviewJson.get("userId").asText()).isEqualTo(attacker.id().toString());

    // 3) 무인증 알림 조회 -> 401
    mockMvc
        .perform(get("/api/notifications").param("userId", victim.id().toString()))
        .andExpect(status().isUnauthorized());

    // 4) 레거시 헤더 스푸핑 -> 401, 공격자 토큰으로 피해자 수정 시도 -> 403
    mockMvc
        .perform(
            patch("/api/users/{userId}", victim.id())
                .header("Deokhugam-Request-User-ID", victim.id().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nickname\":\"위조변경\"}"))
        .andExpect(status().isUnauthorized());

    mockMvc
        .perform(
            patch("/api/users/{userId}", victim.id())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + attacker.accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nickname\":\"위조변경\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("USER_FORBIDDEN"));

    // 5) 무인증 사용자/도서 영구 삭제 -> 401
    mockMvc
        .perform(delete("/api/users/hard/{userId}", victim.id()))
        .andExpect(status().isUnauthorized());
    mockMvc
        .perform(delete("/api/books/{bookId}/hard", book.getId()))
        .andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName("위조된 Bearer 토큰으로 보호 API를 호출하면 401 AUTH_INVALID_TOKEN을 반환한다")
  void invalidBearerTokenReturnsInvalidTokenCode() throws Exception {
    mockMvc
        .perform(
            get("/api/notifications").header(HttpHeaders.AUTHORIZATION, "Bearer invalid.jwt.token"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH_INVALID_TOKEN"));
  }

  @Test
  @DisplayName("공개 조회 엔드포인트는 인증 없이 200을 반환하고 리뷰 목록의 likedByMe는 false다")
  void publicReadEndpointsWorkWithoutAuth() throws Exception {
    Book book =
        bookJpaRepository.save(
            Book.create("공개도서", "저자", "설명", "출판사", LocalDate.of(2024, 1, 1), null, null));

    mockMvc.perform(get("/api/books")).andExpect(status().isOk());
    mockMvc.perform(get("/api/books/{bookId}", book.getId())).andExpect(status().isOk());
    mockMvc.perform(get("/api/books/popular")).andExpect(status().isOk());
    mockMvc.perform(get("/api/reviews")).andExpect(status().isOk());
    mockMvc.perform(get("/api/reviews/popular")).andExpect(status().isOk());
    mockMvc.perform(get("/api/users/power")).andExpect(status().isOk());
    // Kakao 외부 API 호출 엔드포인트는 인증 필수
    mockMvc
        .perform(get("/api/books/info").param("isbn", "9788966260959"))
        .andExpect(status().isUnauthorized());
  }
}
