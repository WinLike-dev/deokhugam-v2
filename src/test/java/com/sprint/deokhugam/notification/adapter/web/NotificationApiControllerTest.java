package com.sprint.deokhugam.notification.adapter.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.GlobalExceptionHandler;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.notification.application.dto.NotificationDto;
import com.sprint.deokhugam.notification.application.dto.NotificationSearchCond;
import com.sprint.deokhugam.notification.application.provided.command.NotificationCommand;
import com.sprint.deokhugam.notification.application.provided.query.NotificationFinder;
import com.sprint.deokhugam.notification.domain.exception.NotificationErrorCode;
import com.sprint.deokhugam.support.SecurityTestHelper;
import com.sprint.deokhugam.user.domain.Role;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Sort.Direction;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class NotificationApiControllerTest {
  private final UUID userId = UUID.randomUUID();
  private final UUID id = UUID.randomUUID();
  private final Instant createdAt = Instant.parse("2026-11-08T00:00:00Z");
  private final NotificationCommand command = mock(NotificationCommand.class);
  private final NotificationFinder finder = mock(NotificationFinder.class);
  private final MockMvc mvc =
      MockMvcBuilders.standaloneSetup(new NotificationApiController(command, finder))
          .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
          .setControllerAdvice(new GlobalExceptionHandler())
          .build();

  @BeforeEach
  void setUp() {
    SecurityTestHelper.setPrincipal(userId, Role.USER);
  }

  @AfterEach
  void tearDown() {
    SecurityTestHelper.clearContext();
  }

  private NotificationDto dto() {
    return NotificationDto.to(
        id, userId, UUID.randomUUID(), "리뷰 스냅샷", "알림 문구", true, createdAt, createdAt);
  }

  @Test
  void 읽음_요청은_인증_주체_ID를_전달하고_200과_알림을_반환한다() throws Exception {
    when(command.confirm(id, userId)).thenReturn(dto());
    mvc.perform(patch("/api/notifications/{id}", id))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(id.toString()))
        .andExpect(jsonPath("$.userId").value(userId.toString()))
        .andExpect(jsonPath("$.reviewContent").value("리뷰 스냅샷"))
        .andExpect(jsonPath("$.confirmed").value(true));
    verify(command).confirm(id, userId);
  }

  @Test
  void 전체_읽음은_204와_빈_본문을_반환한다() throws Exception {
    mvc.perform(patch("/api/notifications/read-all"))
        .andExpect(status().isNoContent())
        .andExpect(content().string(""));
    verify(command).confirmAll(userId);
  }

  @ParameterizedTest
  @EnumSource(NotificationErrorCode.class)
  void 읽음_실패는_도메인_오류의_상태와_코드를_반환한다(NotificationErrorCode error) throws Exception {
    when(command.confirm(id, userId)).thenThrow(new BusinessException(error));
    mvc.perform(patch("/api/notifications/{id}", id))
        .andExpect(status().is(error.getStatus().value()))
        .andExpect(jsonPath("$.code").value(error.getCode()));
  }

  @Test
  void 목록은_인증_주체의_알림을_기본_조건으로_조회한다() throws Exception {
    when(finder.findAllByUser(any()))
        .thenReturn(
            new CursorPageResponse<>(List.of(dto()), id.toString(), createdAt, 1, 10, true));
    mvc.perform(get("/api/notifications"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].id").value(id.toString()))
        .andExpect(jsonPath("$.nextCursor").value(id.toString()))
        .andExpect(jsonPath("$.nextAfter").value(createdAt.toString()))
        .andExpect(jsonPath("$.size").value(1))
        .andExpect(jsonPath("$.totalElements").value(10))
        .andExpect(jsonPath("$.hasNext").value(true));
    verify(finder)
        .findAllByUser(new NotificationSearchCond(userId, Direction.DESC, null, null, 20));
  }

  @Test
  void 다음_페이지의_커서_시각_방향_크기를_변환한다() throws Exception {
    when(finder.findAllByUser(any()))
        .thenReturn(new CursorPageResponse<>(List.of(), null, null, 0, 0, false));
    mvc.perform(
            get("/api/notifications")
                .param("direction", "ASC")
                .param("cursor", id.toString())
                .param("after", createdAt.toString())
                .param("limit", "5"))
        .andExpect(status().isOk());
    ArgumentCaptor<NotificationSearchCond> captor =
        ArgumentCaptor.forClass(NotificationSearchCond.class);
    verify(finder).findAllByUser(captor.capture());
    assertThat(captor.getValue())
        .isEqualTo(new NotificationSearchCond(userId, Direction.ASC, id, createdAt, 5));
  }

  @Test
  void 커서와_after중_하나만_오면_400이다() throws Exception {
    mvc.perform(get("/api/notifications").param("cursor", id.toString()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"));
    verifyNoInteractions(finder);
  }
}
