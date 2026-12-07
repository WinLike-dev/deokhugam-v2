package com.sprint.deokhugam.auth.adapter.security;

import com.sprint.deokhugam.auth.application.required.TokenProviderPort;
import com.sprint.deokhugam.auth.domain.AuthErrorCode;
import com.sprint.deokhugam.auth.domain.AuthPrincipal;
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

// Authorization: Bearer 헤더에서 Access Token을 검증해 SecurityContext에 넣는다
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

  public static final String AUTH_ERROR_ATTRIBUTE = "auth.errorCode";
  private static final String BEARER_PREFIX = "Bearer ";

  private final TokenProviderPort tokenProviderPort;

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String header = request.getHeader(HttpHeaders.AUTHORIZATION);
    if (header != null && header.startsWith(BEARER_PREFIX)) {
      String token = header.substring(BEARER_PREFIX.length()).trim();
      if (!token.isEmpty()) {
        try {
          AuthPrincipal principal = tokenProviderPort.parseAccessToken(token);
          UsernamePasswordAuthenticationToken authentication =
              UsernamePasswordAuthenticationToken.authenticated(
                  principal, null, principal.authorities());
          SecurityContextHolder.getContext().setAuthentication(authentication);
        } catch (BusinessException e) {
          SecurityContextHolder.clearContext();
          request.setAttribute(AUTH_ERROR_ATTRIBUTE, AuthErrorCode.INVALID_TOKEN);
        }
      }
    }
    filterChain.doFilter(request, response);
  }
}
