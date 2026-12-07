package com.sprint.deokhugam.auth.adapter.security;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sprint.deokhugam.auth.application.required.TokenProviderPort;
import com.sprint.deokhugam.auth.application.required.TokenStorePort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(
    controllers = SecurityConfigTest.ProbeController.class,
    properties = "app.security.permit-prometheus=true")
@Import({
  SecurityConfig.class,
  JwtAuthenticationFilter.class,
  JsonAuthenticationEntryPoint.class,
  JsonAccessDeniedHandler.class,
  SecurityConfigTest.ProbeController.class
})
class PublicPrometheusSecurityConfigTest {

  @Autowired private MockMvc mockMvc;
  @MockitoBean private TokenProviderPort tokenProviderPort;
  @MockitoBean private TokenStorePort tokenStorePort;

  @Test
  @DisplayName("Prometheus 공개 설정에서는 익명·USER·ADMIN 모두 지표를 조회할 수 있다")
  void prometheusAllowsAllRolesWhenEnabled() throws Exception {
    mockMvc.perform(get("/actuator/prometheus")).andExpect(status().isOk());
    mockMvc
        .perform(get("/actuator/prometheus").with(user("reader").roles("USER")))
        .andExpect(status().isOk());
    mockMvc
        .perform(get("/actuator/prometheus").with(user("admin").roles("ADMIN")))
        .andExpect(status().isOk());
  }

  @Test
  @DisplayName("Prometheus 공개 설정도 관리자 경로의 권한 제한은 유지한다")
  void publicPrometheusDoesNotExposeAdminEndpoints() throws Exception {
    mockMvc
        .perform(get("/api/admin/jobs"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
    mockMvc
        .perform(get("/api/admin/jobs").with(user("reader").roles("USER")))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
    mockMvc
        .perform(get("/api/admin/jobs").with(user("admin").roles("ADMIN")))
        .andExpect(status().isOk());
  }
}
