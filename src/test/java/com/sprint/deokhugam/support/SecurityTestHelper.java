package com.sprint.deokhugam.support;

import com.sprint.deokhugam.auth.domain.AuthPrincipal;
import com.sprint.deokhugam.user.domain.Role;
import java.util.UUID;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

// 컨트롤러·통합 테스트에서 인증 주체를 주입하는 헬퍼
public final class SecurityTestHelper {

  private SecurityTestHelper() {}

  public static RequestPostProcessor authUser(UUID userId) {
    return auth(userId, "user@example.com", Role.USER);
  }

  public static RequestPostProcessor authAdmin(UUID userId) {
    return auth(userId, "admin@deokhugam.local", Role.ADMIN);
  }

  public static RequestPostProcessor auth(UUID userId, String email, Role role) {
    AuthPrincipal principal = new AuthPrincipal(userId, email, role);
    Authentication authentication =
        UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.authorities());
    return SecurityMockMvcRequestPostProcessors.authentication(authentication);
  }

  public static void setPrincipal(UUID userId, Role role) {
    AuthPrincipal principal = new AuthPrincipal(userId, "user@example.com", role);
    Authentication authentication =
        UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.authorities());
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  public static void clearContext() {
    SecurityContextHolder.clearContext();
  }
}
