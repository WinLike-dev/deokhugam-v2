package com.sprint.deokhugam.user.adapter.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.sprint.deokhugam.auth.adapter.jwt.JwtProperties;
import com.sprint.deokhugam.auth.adapter.web.AuthCookieHelper;
import com.sprint.deokhugam.auth.application.provided.AuthUseCase;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.GlobalExceptionHandler;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.support.SecurityTestHelper;
import com.sprint.deokhugam.user.application.UserDeletionService;
import com.sprint.deokhugam.user.application.dto.command.RegisterUserCommand;
import com.sprint.deokhugam.user.application.dto.query.PowerUserSearchCond;
import com.sprint.deokhugam.user.application.dto.result.PowerUserResult;
import com.sprint.deokhugam.user.application.dto.result.UserResult;
import com.sprint.deokhugam.user.application.provided.command.UserCleanupUseCase;
import com.sprint.deokhugam.user.application.provided.command.UserCommand;
import com.sprint.deokhugam.user.application.provided.query.UserFinder;
import com.sprint.deokhugam.user.domain.Role;
import com.sprint.deokhugam.user.domain.exception.UserErrorCode;
import com.sprint.deokhugam.user.domain.ranking.RankingPeriod;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Sort.Direction;
import org.springframework.http.MediaType;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 실제 컨트롤러/검증/인증 주체 리졸버/예외 핸들러를 사용하고 유스케이스만 대체한다. */
class UserApiControllerTest {
  private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final Instant CREATED_AT = Instant.parse("2026-11-04T01:00:00Z");
  private final UserCommand commands = mock(UserCommand.class);
  private final UserFinder finder = mock(UserFinder.class);
  private final UserCleanupUseCase cleanup = mock(UserCleanupUseCase.class);
  private final AuthUseCase authUseCase = mock(AuthUseCase.class);
  private final AuthCookieHelper authCookieHelper =
      new AuthCookieHelper(
          new JwtProperties(
              "deokhugam-unit-test-jwt-secret-key-at-least-32-bytes",
              "deokhugam",
              java.time.Duration.ofMinutes(15),
              java.time.Duration.ofDays(7),
              false));
  private final MockMvc mvc =
      MockMvcBuilders.standaloneSetup(
              new UserApiController(
                  commands,
                  finder,
                  new UserDeletionService(commands, cleanup, authUseCase),
                  authCookieHelper))
          .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
          .setControllerAdvice(new GlobalExceptionHandler())
          .build();

  @AfterEach
  void tearDown() {
    SecurityTestHelper.clearContext();
  }

  private UserResult result() {
    return new UserResult(ID, "user@example.com", "테스터", CREATED_AT);
  }

  @Test
  void 물리_삭제는_정리_유스케이스를_호출하고_204를_반환한다() throws Exception {
    mvc.perform(delete("/api/users/hard/{userId}", ID))
        .andExpect(status().isNoContent())
        .andExpect(content().string(""));

    verify(cleanup).cleanupUserWithRelatedData(ID);
    verifyNoInteractions(commands, finder);
  }

  @Test
  void 회원가입은_명령으로_변환하고_201_응답에_비밀번호를_노출하지_않는다() throws Exception {
    when(commands.registerUser(any())).thenReturn(result());
    mvc.perform(
            post("/api/users")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"email":"user@example.com","nickname":"테스터","password":"Password1!"}
                    """))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.id").value(ID.toString()))
        .andExpect(jsonPath("$.email").value("user@example.com"))
        .andExpect(jsonPath("$.nickname").value("테스터"))
        .andExpect(jsonPath("$.role").value("USER"))
        .andExpect(jsonPath("$.createdAt").value(CREATED_AT.toString()))
        .andExpect(jsonPath("$.password").doesNotExist());
    verify(commands).registerUser(new RegisterUserCommand("user@example.com", "테스터", "Password1!"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"email\":\"bad-email\",\"nickname\":\"테스터\",\"password\":\"Password1!\"}",
        "{\"email\":\"user@example.com\",\"nickname\":\" \",\"password\":\"Password1!\"}",
        "{\"email\":\"user@example.com\",\"nickname\":\"테스터\",\"password\":\"weak\"}"
      })
  void 잘못된_가입_입력은_서비스_호출_없이_400이다(String json) throws Exception {
    mvc.perform(post("/api/users").contentType(MediaType.APPLICATION_JSON).content(json))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"));
    verifyNoInteractions(commands);
  }

  @Test
  void 중복_이메일은_409와_에러코드를_반환한다() throws Exception {
    when(commands.registerUser(any()))
        .thenThrow(new BusinessException(UserErrorCode.DUPLICATE_EMAIL));
    mvc.perform(
            post("/api/users")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"email":"user@example.com","nickname":"테스터","password":"Password1!"}
                    """))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("USER_DUPLICATE_EMAIL"));
  }

  @Test
  void 상세_조회는_웹_응답으로_변환한다() throws Exception {
    when(finder.getUserDetail(ID)).thenReturn(result());
    mvc.perform(get("/api/users/{id}", ID))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.email").value("user@example.com"));
  }

  @Test
  void 없는_유저는_404다() throws Exception {
    when(finder.getUserDetail(ID)).thenThrow(new BusinessException(UserErrorCode.NOT_FOUND));
    mvc.perform(get("/api/users/{id}", ID))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
  }

  @Test
  void 수정은_인증_주체_ID를_전달한다() throws Exception {
    SecurityTestHelper.setPrincipal(ID, Role.USER);
    when(commands.update(ID, ID, "새닉네임"))
        .thenReturn(new UserResult(ID, "user@example.com", "새닉네임", CREATED_AT));
    mvc.perform(
            patch("/api/users/{id}", ID)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nickname\":\"새닉네임\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.nickname").value("새닉네임"));
    verify(commands).update(ID, ID, "새닉네임");
  }

  @Test
  void 다른_사용자의_수정은_403이다() throws Exception {
    UUID other = UUID.randomUUID();
    SecurityTestHelper.setPrincipal(other, Role.USER);
    when(commands.update(ID, other, "새닉네임"))
        .thenThrow(new BusinessException(UserErrorCode.FORBIDDEN));
    mvc.perform(
            patch("/api/users/{id}", ID)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nickname\":\"새닉네임\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("USER_FORBIDDEN"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "a", "123456789012345678901"})
  void 잘못된_닉네임_수정은_400이다(String nickname) throws Exception {
    SecurityTestHelper.setPrincipal(ID, Role.USER);
    mvc.perform(
            patch("/api/users/{id}", ID)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nickname\":\"" + nickname + "\"}"))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(commands);
  }

  @Test
  void 탈퇴는_인증_주체_ID를_전달하고_세션을_무효화한_뒤_204를_반환한다() throws Exception {
    SecurityTestHelper.setPrincipal(ID, Role.USER);
    mvc.perform(delete("/api/users/{id}", ID).header("Authorization", "Bearer test-token"))
        .andExpect(status().isNoContent())
        .andExpect(content().string(""));
    verify(commands).withdraw(ID, ID);
    verify(authUseCase).revokeAllSessions(ID, "test-token");
  }

  @Test
  void 파워_조회는_인증_없이_결과와_페이지_메타데이터를_보존한다() throws Exception {
    String cursor = "ALL_TIME|2026-11-05|165|" + ID;
    PowerUserResult power =
        new PowerUserResult(ID, "테스터", RankingPeriod.ALL_TIME, CREATED_AT, 3, 1.65, 1.7, 1, 2);
    when(finder.findPowerUsers(any()))
        .thenReturn(new CursorPageResponse<>(List.of(power), cursor, CREATED_AT, 1, 42, true));

    mvc.perform(get("/api/users/power"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].userId").value(ID.toString()))
        .andExpect(jsonPath("$.content[0].period").value("ALL_TIME"))
        .andExpect(jsonPath("$.content[0].rank").value(3))
        .andExpect(jsonPath("$.content[0].score").value(1.65))
        .andExpect(jsonPath("$.content[0].reviewScoreSum").value(1.7))
        .andExpect(jsonPath("$.content[0].likeCount").value(1))
        .andExpect(jsonPath("$.content[0].commentCount").value(2))
        .andExpect(jsonPath("$.nextCursor").value(cursor))
        .andExpect(jsonPath("$.nextAfter").value(CREATED_AT.toString()))
        .andExpect(jsonPath("$.size").value(1))
        .andExpect(jsonPath("$.totalElements").value(42))
        .andExpect(jsonPath("$.hasNext").value(true));
    ArgumentCaptor<PowerUserSearchCond> captor = ArgumentCaptor.forClass(PowerUserSearchCond.class);
    verify(finder).findPowerUsers(captor.capture());
    assertThat(captor.getValue())
        .isEqualTo(new PowerUserSearchCond(RankingPeriod.ALL_TIME, Direction.ASC, null, null, 20));
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "101", "-1"})
  void 잘못된_페이지_크기는_400이다(String limit) throws Exception {
    mvc.perform(get("/api/users/power").param("limit", limit)).andExpect(status().isBadRequest());
    verifyNoInteractions(finder);
  }

  @Test
  void 커서와_after는_함께_전달해야_한다() throws Exception {
    mvc.perform(get("/api/users/power").param("cursor", "cursor"))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(finder);
  }

  @Test
  void 잘못된_경로_UUID는_400이다() throws Exception {
    mvc.perform(get("/api/users/not-a-uuid")).andExpect(status().isBadRequest());
    verifyNoInteractions(finder);
  }
}
