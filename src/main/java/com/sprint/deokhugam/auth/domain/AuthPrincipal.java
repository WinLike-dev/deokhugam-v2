package com.sprint.deokhugam.auth.domain;

import com.sprint.deokhugam.user.domain.Role;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

// 인증이 끝난 요청의 주체 정보. 컨트롤러에서 @AuthenticationPrincipal로 꺼낸다
public record AuthPrincipal(UUID userId, String email, Role role) {

  public boolean isAdmin() {
    return role == Role.ADMIN;
  }

  public Collection<? extends GrantedAuthority> authorities() {
    return List.of(new SimpleGrantedAuthority("ROLE_" + role.name()));
  }
}
