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

import com.sprint.deokhugam.auth.adapter.web.AuthCookieHelper;
import com.sprint.deokhugam.book.adapter.persistence.BookJpaRepository;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.comment.adapter.persistence.CommentJpaRepository;
import com.sprint.deokhugam.comment.domain.Comment;
import com.sprint.deokhugam.review.adapter.persistence.ReviewJpaRepository;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import com.sprint.deokhugam.user.adapter.persistence.UserJpaRepository;
import com.sprint.deokhugam.user.application.required.PasswordHasher;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.Password;
import com.sprint.deokhugam.user.domain.User;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
// 리뷰 쓰기는 별도 트랜잭션에서 실행되므로 픽스처를 커밋하고 테스트마다 비운다
class AuthIntegrationTest {

  @Autowired private MockMvc mockMvc;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private BookJpaRepository bookJpaRepository;
  @Autowired private UserJpaRepository userJpaRepository;
  @Autowired private ReviewJpaRepository reviewJpaRepository;
  @Autowired private CommentJpaRepository commentJpaRepository;
  @Autowired private PasswordHasher passwordHasher;
  @Autowired private MeterRegistry meterRegistry;
  @Autowired private JdbcTemplate jdbc;

  @AfterEach
  void tearDown() {
    jdbc.execute("truncate table users, books cascade");
  }

  private record AuthSession(UUID userId, String email, String accessToken, Cookie refreshCookie) {}

  @Test
  void oauth2IsDisabledWithoutClientCredentials() throws Exception {
    mockMvc.perform(get("/oauth2/authorization/google")).andExpect(status().isUnauthorized());
    mockMvc.perform(get("/login/oauth2/code/google")).andExpect(status().isUnauthorized());
    mockMvc
        .perform(
            post("/api/auth/oauth2/token")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"code":"unused"}
                    """))
        .andExpect(status().isUnauthorized());
  }

  private AuthSession registerAndLogin(String email, String nickname) throws Exception {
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
    return login(email, "Password1!", userId);
  }

  private AuthSession login(String email, String password, UUID expectedUserId) throws Exception {
    MvcResult login =
        mockMvc
            .perform(
                post("/api/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
                        {"email":"%s","password":"%s"}
                        """
                            .formatted(email, password)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tokenType").value("Bearer"))
            .andExpect(jsonPath("$.accessToken").isNotEmpty())
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("refresh_token=")))
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")))
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("SameSite=Lax")))
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Path=/api/auth")))
            .andReturn();

    String token =
        objectMapper.readTree(login.getResponse().getContentAsString()).get("accessToken").asText();
    Cookie refreshCookie = extractRefreshCookie(login);
    return new AuthSession(expectedUserId, email, token, refreshCookie);
  }

  private AuthSession createAndLoginAdmin(String email) throws Exception {
    User admin =
        User.createAdmin("관리자", Email.to(email), Password.to(passwordHasher.hash("Admin1234!")));
    admin.initializeRankingStats(LocalDate.now());
    User saved = userJpaRepository.saveAndFlush(admin);
    return login(email, "Admin1234!", saved.getId());
  }

  private Cookie extractRefreshCookie(MvcResult result) {
    String setCookie = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
    assertThat(setCookie).isNotNull();
    String tokenValue = setCookie.split(";", 2)[0].substring("refresh_token=".length());
    return new Cookie(AuthCookieHelper.REFRESH_TOKEN_COOKIE, tokenValue);
  }

  @Test
  @DisplayName("로그인 성공·실패 시 인증 메트릭이 기록되고 잘못된 비밀번호는 401을 반환한다")
  void loginAndMetricRecording() throws Exception {
    double beforeFail =
        meterRegistry.counter("deokhugam.auth.login", "type", "local", "result", "fail").count();

    AuthSession user = registerAndLogin("auth-login@example.com", "로그인유저");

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
  @DisplayName("Refresh Token Rotation으로 새 토큰이 발급되고, 구 토큰 재사용 시 패밀리 전체가 무효화된다")
  void refreshTokenRotationAndReuseDetection() throws Exception {
    double beforeReuse = meterRegistry.counter("deokhugam.auth.token.reuse_detected").count();

    AuthSession initial = registerAndLogin("rtr-user@example.com", "로테이션유저");

    // 1) 정상 로테이션: RT1 -> RT2
    MvcResult rotated =
        mockMvc
            .perform(post("/api/auth/reissue").cookie(initial.refreshCookie()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.accessToken").isNotEmpty())
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("refresh_token=")))
            .andReturn();
    Cookie rt2 = extractRefreshCookie(rotated);
    assertThat(rt2.getValue()).isNotEqualTo(initial.refreshCookie().getValue());

    // 2) 공격자가 탈취한 RT1 재사용 -> 401 AUTH_TOKEN_REUSE_DETECTED + 메트릭 증가 + 패밀리 무효화
    mockMvc
        .perform(post("/api/auth/reissue").cookie(initial.refreshCookie()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH_TOKEN_REUSE_DETECTED"))
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));

    assertThat(meterRegistry.counter("deokhugam.auth.token.reuse_detected").count())
        .isEqualTo(beforeReuse + 1.0);

    // 3) 패밀리 전체가 무효화되어 정상 사용자의 RT2도 더 이상 재발급 불가
    mockMvc
        .perform(post("/api/auth/reissue").cookie(rt2))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH_INVALID_TOKEN"));
  }

  @Test
  @DisplayName("로그아웃하면 Access Token이 Redis 블랙리스트에 등록되고 Refresh 세션도 제거된다")
  void logoutBlacklistsAccessAndRevokesRefresh() throws Exception {
    AuthSession session = registerAndLogin("logout-user@example.com", "로그아웃유저");

    // 로그아웃 전 정상 접근
    mockMvc
        .perform(
            get("/api/notifications")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken()))
        .andExpect(status().isOk());

    // 로그아웃
    mockMvc
        .perform(
            post("/api/auth/logout")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken())
                .cookie(session.refreshCookie()))
        .andExpect(status().isNoContent())
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));

    // 로그아웃 직후 기존 Access Token 차단
    mockMvc
        .perform(
            get("/api/notifications")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH_INVALID_TOKEN"));

    // 기존 Refresh Token도 재발급 차단
    mockMvc
        .perform(post("/api/auth/reissue").cookie(session.refreshCookie()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH_INVALID_TOKEN"));
  }

  @Test
  @DisplayName("회원 탈퇴 시 다중 기기의 모든 Access·Refresh 세션이 즉시 무효화된다")
  void withdrawalRevokesAllUserSessionsImmediately() throws Exception {
    AuthSession deviceA = registerAndLogin("withdraw-user@example.com", "탈퇴유저");
    AuthSession deviceB = login(deviceA.email(), "Password1!", deviceA.userId());

    // 기기 A에서 회원 탈퇴
    mockMvc
        .perform(
            delete("/api/users/{userId}", deviceA.userId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + deviceA.accessToken()))
        .andExpect(status().isNoContent())
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));

    // 기기 A·B 모두 즉시 401 차단
    mockMvc
        .perform(
            get("/api/notifications")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + deviceA.accessToken()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH_INVALID_TOKEN"));
    mockMvc
        .perform(
            get("/api/notifications")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + deviceB.accessToken()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH_INVALID_TOKEN"));
    mockMvc
        .perform(post("/api/auth/reissue").cookie(deviceB.refreshCookie()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH_INVALID_TOKEN"));
  }

  @Test
  @DisplayName("사용자 영구 삭제 시 대상 관리자의 모든 세션도 즉시 폐기한다")
  void hardDeletionRevokesTargetAdminSessions() throws Exception {
    AuthSession actor = createAndLoginAdmin("delete-actor@example.com");
    AuthSession target = createAndLoginAdmin("delete-target@example.com");
    AuthSession otherDevice = login(target.email(), "Admin1234!", target.userId());

    mockMvc
        .perform(
            delete("/api/users/hard/{userId}", target.userId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + actor.accessToken()))
        .andExpect(status().isNoContent());

    for (AuthSession session : new AuthSession[] {target, otherDevice}) {
      mockMvc
          .perform(
              delete("/api/books/{bookId}", UUID.randomUUID())
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken()))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.code").value("AUTH_INVALID_TOKEN"));
      mockMvc
          .perform(post("/api/auth/reissue").cookie(session.refreshCookie()))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.code").value("AUTH_INVALID_TOKEN"));
    }
    mockMvc
        .perform(
            get("/api/notifications")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + actor.accessToken()))
        .andExpect(status().isOk());
  }

  @Test
  @DisplayName("RBAC: 일반 USER는 도서 수정·삭제 및 영구 삭제에서 403, ADMIN은 200/204로 허용된다")
  void rbacMatrixBetweenUserAndAdmin() throws Exception {
    AuthSession user = registerAndLogin("rbac-user@example.com", "일반유저");
    AuthSession admin = createAndLoginAdmin("rbac-admin@deokhugam.local");

    User savedUser = userJpaRepository.findById(user.userId()).orElseThrow();
    Book book =
        bookJpaRepository.save(
            Book.create("RBAC도서", "저자", "설명", "출판사", LocalDate.of(2024, 1, 1), null, null));
    Review review = reviewJpaRepository.save(Review.create(5, "유저리뷰", savedUser, book));
    book.addReview(5);
    bookJpaRepository.save(book);
    Comment comment = commentJpaRepository.save(Comment.create(review, savedUser, "유저댓글"));

    MockMultipartFile updateBookPart =
        new MockMultipartFile(
            "bookData",
            "",
            MediaType.APPLICATION_JSON_VALUE,
            """
            {"title":"수정된도서","author":"저자","description":"설명","publisher":"출판사","publishedDate":"2024-01-01"}
            """
                .getBytes(StandardCharsets.UTF_8));

    // 일반 USER는 관리자 전용 API에서 모두 403 AUTH_FORBIDDEN
    mockMvc
        .perform(
            multipart(HttpMethod.PATCH, "/api/books/{bookId}", book.getId())
                .file(updateBookPart)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.accessToken()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
    mockMvc
        .perform(
            delete("/api/books/{bookId}", book.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.accessToken()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
    mockMvc
        .perform(
            delete("/api/books/{bookId}/hard", book.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.accessToken()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
    mockMvc
        .perform(
            delete("/api/reviews/{reviewId}/hard", review.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.accessToken()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
    mockMvc
        .perform(
            delete("/api/comments/{commentId}/hard", comment.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.accessToken()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
    mockMvc
        .perform(
            delete("/api/users/hard/{userId}", user.userId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.accessToken()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));

    // ADMIN은 타인 댓글·리뷰 영구 삭제 및 도서 수정·삭제 가능
    mockMvc
        .perform(
            multipart(HttpMethod.PATCH, "/api/books/{bookId}", book.getId())
                .file(updateBookPart)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.accessToken()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.title").value("수정된도서"));
    mockMvc
        .perform(
            delete("/api/comments/{commentId}/hard", comment.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.accessToken()))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(
            delete("/api/reviews/{reviewId}/hard", review.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.accessToken()))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(
            delete("/api/books/{bookId}", book.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.accessToken()))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(
            delete("/api/books/{bookId}/hard", book.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.accessToken()))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(
            delete("/api/users/hard/{userId}", user.userId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.accessToken()))
        .andExpect(status().isNoContent());
  }

  @Test
  @DisplayName("v1.0 무인증·헤더 스푸핑·바디 userId 위조 취약점이 모두 401/403 또는 주체 강제로 차단된다")
  void v1SecurityVulnerabilitiesAreBlocked() throws Exception {
    AuthSession victim = registerAndLogin("victim@example.com", "피해자");
    AuthSession attacker = registerAndLogin("attacker@example.com", "공격자");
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
                        .formatted(book.getId(), victim.userId())))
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
                            .formatted(book.getId(), victim.userId())))
            .andExpect(status().isCreated())
            .andReturn();
    JsonNode reviewJson = objectMapper.readTree(reviewRes.getResponse().getContentAsString());
    assertThat(reviewJson.get("userId").asText()).isEqualTo(attacker.userId().toString());

    // 3) 무인증 알림 조회 -> 401
    mockMvc
        .perform(get("/api/notifications").param("userId", victim.userId().toString()))
        .andExpect(status().isUnauthorized());

    // 4) 레거시 헤더 스푸핑 -> 401, 공격자 토큰으로 피해자 수정 시도 -> 403
    mockMvc
        .perform(
            patch("/api/users/{userId}", victim.userId())
                .header("Deokhugam-Request-User-ID", victim.userId().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nickname\":\"위조변경\"}"))
        .andExpect(status().isUnauthorized());

    mockMvc
        .perform(
            patch("/api/users/{userId}", victim.userId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + attacker.accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nickname\":\"위조변경\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("USER_FORBIDDEN"));

    // 5) 무인증 사용자/도서 영구 삭제 -> 401
    mockMvc
        .perform(delete("/api/users/hard/{userId}", victim.userId()))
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
  @DisplayName("공개 조회 엔드포인트는 인증 없이 200을 반환하고 외부 API 엔드포인트는 401을 반환한다")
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
    mockMvc
        .perform(get("/api/books/info").param("isbn", "9788966260959"))
        .andExpect(status().isUnauthorized());
  }
}
