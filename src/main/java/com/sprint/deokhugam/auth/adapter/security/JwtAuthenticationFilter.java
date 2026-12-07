package com.sprint.deokhugam.auth.adapter.security;

import com.sprint.deokhugam.auth.application.required.TokenProviderPort;
import com.sprint.deokhugam.auth.application.required.TokenStorePort;
import com.sprint.deokhugam.auth.domain.AuthErrorCode;
import com.sprint.deokhugam.auth.domain.AuthPrincipal;
import com.sprint.deokhugam.auth.domain.ParsedAccessToken;
import com.sprint.deokhugam.common.exception.BusinessException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

// Authorization: Bearer 헤더의 Access Token 서명과 Redis 블랙리스트를 검증한다
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

  public static final String AUTH_ERROR_ATTRIBUTE = "auth.errorCode";
  private static final String BEARER_PREFIX = "Bearer ";

  private final TokenProviderPort tokenProviderPort;
  private final TokenStorePort tokenStorePort;

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String header = request.getHeader(HttpHeaders.AUTHORIZATION);
    if (header != null && header.startsWith(BEARER_PREFIX)) {
      String token = header.substring(BEARER_PREFIX.length()).trim();
      if (!token.isEmpty()) {
        try {
          ParsedAccessToken parsed = tokenProviderPort.parseAccessToken(token);
          AuthPrincipal principal = parsed.principal();
          if (tokenStorePort.isAccessTokenRevoked(
              principal.userId(), parsed.jti(), parsed.issuedAt())) {
            SecurityContextHolder.clearContext();
            request.setAttribute(AUTH_ERROR_ATTRIBUTE, AuthErrorCode.INVALID_TOKEN);
          } else {
            UsernamePasswordAuthenticationToken authentication =
                UsernamePasswordAuthenticationToken.authenticated(
                    principal, null, principal.authorities());
            SecurityContextHolder.getContext().setAuthentication(authentication);
          }
        } catch (BusinessException e) {
          SecurityContextHolder.clearContext();
          request.setAttribute(AUTH_ERROR_ATTRIBUTE, AuthErrorCode.INVALID_TOKEN);
        }
      }
    }
    filterChain.doFilter(request, response);
  }
}
