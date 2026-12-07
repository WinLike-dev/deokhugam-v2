package com.sprint.deokhugam.auth.adapter.security;

import com.sprint.deokhugam.auth.adapter.jwt.JwtProperties;
import com.sprint.deokhugam.auth.adapter.oauth2.OAuth2LoginConfiguration;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
@EnableConfigurationProperties({JwtProperties.class, AdminBootstrapProperties.class})
@RequiredArgsConstructor
public class SecurityConfig {

  private final JwtAuthenticationFilter jwtAuthenticationFilter;
  private final JsonAuthenticationEntryPoint authenticationEntryPoint;
  private final JsonAccessDeniedHandler accessDeniedHandler;

  @Value("${app.security.permit-prometheus:false}")
  private boolean permitPrometheus;

  @Bean
  public SecurityFilterChain securityFilterChain(
      HttpSecurity http, ObjectProvider<OAuth2LoginConfiguration> oauth2Login) throws Exception {
    OAuth2LoginConfiguration oauth2 = oauth2Login.getIfAvailable();
    http.csrf(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .exceptionHandling(
            ex ->
                ex.authenticationEntryPoint(authenticationEntryPoint)
                    .accessDeniedHandler(accessDeniedHandler))
        .authorizeHttpRequests(
            auth -> {
              // 인증 없이 접근 가능한 엔드포인트
              auth.requestMatchers(
                      HttpMethod.POST, "/api/users", "/api/auth/login", "/api/auth/reissue")
                  .permitAll();
              if (oauth2 != null) {
                auth.requestMatchers(HttpMethod.POST, "/api/auth/oauth2/token").permitAll();
                auth.requestMatchers(HttpMethod.GET, "/oauth2/**", "/login/oauth2/**").permitAll();
              }
              auth.requestMatchers(HttpMethod.GET, "/api/books/info").authenticated();
              auth.requestMatchers(
                      HttpMethod.GET,
                      "/api/books",
                      "/api/books/popular",
                      "/api/books/*",
                      "/api/reviews",
                      "/api/reviews/popular",
                      "/api/reviews/*",
                      "/api/comments",
                      "/api/users/power")
                  .permitAll();
              auth.requestMatchers(
                      "/swagger-ui/**",
                      "/swagger-ui.html",
                      "/v3/api-docs/**",
                      "/actuator/health",
                      "/actuator/info")
                  .permitAll();

              // ADMIN 전용 엔드포인트
              auth.requestMatchers(HttpMethod.PATCH, "/api/books/*").hasRole("ADMIN");
              auth.requestMatchers(
                      HttpMethod.DELETE,
                      "/api/books/*",
                      "/api/books/*/hard",
                      "/api/reviews/*/hard",
                      "/api/comments/*/hard",
                      "/api/users/hard/*")
                  .hasRole("ADMIN");
              auth.requestMatchers("/api/admin/**").hasRole("ADMIN");
              if (permitPrometheus) {
                auth.requestMatchers("/actuator/prometheus").permitAll();
              } else {
                auth.requestMatchers("/actuator/prometheus").hasRole("ADMIN");
              }

              auth.anyRequest().authenticated();
            })
        .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

    if (oauth2 != null) {
      oauth2.configure(http);
    }
    return http.build();
  }
}
