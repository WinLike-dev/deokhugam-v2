package com.sprint.deokhugam.user.adapter.web;

import com.sprint.deokhugam.auth.adapter.web.AuthController;
import com.sprint.deokhugam.auth.adapter.web.AuthCookieHelper;
import com.sprint.deokhugam.auth.domain.AuthPrincipal;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.user.adapter.dto.req.UserRegisterRequest;
import com.sprint.deokhugam.user.adapter.dto.req.UserUpdateRequest;
import com.sprint.deokhugam.user.adapter.dto.res.PowerUserResponse;
import com.sprint.deokhugam.user.adapter.dto.res.UserResponse;
import com.sprint.deokhugam.user.application.UserDeletionService;
import com.sprint.deokhugam.user.application.dto.command.RegisterUserCommand;
import com.sprint.deokhugam.user.application.dto.query.PowerUserSearchCond;
import com.sprint.deokhugam.user.application.dto.result.PowerUserResult;
import com.sprint.deokhugam.user.application.dto.result.UserResult;
import com.sprint.deokhugam.user.application.provided.command.UserCommand;
import com.sprint.deokhugam.user.application.provided.query.UserFinder;
import com.sprint.deokhugam.user.domain.ranking.RankingPeriod;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort.Direction;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/users")
public class UserApiController {

  private final UserCommand userCommand;
  private final UserFinder userFinder;
  private final UserDeletionService userDeletionService;
  private final AuthCookieHelper authCookieHelper;

  @DeleteMapping("/hard/{userId}")
  public ResponseEntity<Void> hardDelete(@PathVariable UUID userId) {
    userDeletionService.hardDelete(userId);
    return ResponseEntity.noContent().build();
  }

  @PostMapping
  public ResponseEntity<UserResponse> register(@Valid @RequestBody UserRegisterRequest request) {
    RegisterUserCommand command = request.toCommand();
    UserResult userResult = userCommand.registerUser(command);

    return ResponseEntity.status(HttpStatus.CREATED).body(UserResponse.from(userResult));
  }

  @GetMapping("/{userId}")
  public ResponseEntity<UserResponse> getUser(@PathVariable UUID userId) {
    UserResult result = userFinder.getUserDetail(userId);
    UserResponse userResponse = UserResponse.from(result);
    return ResponseEntity.ok(userResponse);
  }

  @PatchMapping("/{userId}")
  public ResponseEntity<UserResponse> update(
      @AuthenticationPrincipal AuthPrincipal principal,
      @PathVariable UUID userId,
      @RequestBody @Valid UserUpdateRequest request) {
    UserResult result = userCommand.update(userId, principal.userId(), request.nickname());

    return ResponseEntity.ok(UserResponse.from(result));
  }

  @DeleteMapping("/{userId}")
  public ResponseEntity<Void> delete(
      @AuthenticationPrincipal AuthPrincipal principal,
      @PathVariable UUID userId,
      @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authHeader) {

    userDeletionService.withdraw(
        userId, principal.userId(), AuthController.extractBearerToken(authHeader));

    return ResponseEntity.noContent()
        .header(HttpHeaders.SET_COOKIE, authCookieHelper.expireRefreshTokenCookie().toString())
        .build();
  }

  @GetMapping("/power")
  public ResponseEntity<CursorPageResponse<PowerUserResponse>> getPowerUsers(
      @RequestParam(defaultValue = "ALL_TIME") RankingPeriod period,
      @RequestParam(defaultValue = "ASC") Direction direction,
      @RequestParam(required = false) String cursor,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
          Instant after,
      @RequestParam(defaultValue = "20") int limit) {
    PowerUserSearchCond condition =
        new PowerUserSearchCond(period, direction, cursor, after, limit);

    CursorPageResponse<PowerUserResult> result = userFinder.findPowerUsers(condition);

    List<PowerUserResponse> content =
        result.content().stream().map(PowerUserResponse::from).toList();

    CursorPageResponse<PowerUserResponse> response =
        new CursorPageResponse<>(
            content,
            result.nextCursor(),
            result.nextAfter(),
            result.size(),
            result.totalElements(),
            result.hasNext());

    return ResponseEntity.ok(response);
  }
}
