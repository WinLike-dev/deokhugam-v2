package com.sprint.deokhugam.auth;

import static com.sprint.deokhugam.support.SecurityTestHelper.authAdmin;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.JOSEException;
import com.sprint.deokhugam.auth.adapter.web.AuthCookieHelper;
import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import com.sprint.deokhugam.user.adapter.persistence.UserJpaRepository;
import com.sprint.deokhugam.user.application.provided.command.SocialAccountLogin;
import com.sprint.deokhugam.user.application.provided.command.SocialAccountLogin.Profile;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.Password;
import com.sprint.deokhugam.user.domain.SocialProvider;
import com.sprint.deokhugam.user.domain.User;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
    properties = {
      "app.oauth2.enabled=true", "app.oauth2.google-client-id=google-client",
      "app.oauth2.google-client-secret=google-secret", "app.oauth2.kakao-client-id=kakao-client",
      "app.oauth2.kakao-client-secret=kakao-secret"
    })
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({IntegrationTestcontainersConfig.class, OAuth2AuthIntegrationTest.ProviderConfig.class})
class OAuth2AuthIntegrationTest {

  private static final String CALLBACK = "http://localhost:3000/oauth2/callback";
  private static final String FAILURE = "http://localhost:3000/oauth2/error";

  @Autowired private MockMvc mockMvc;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private OAuth2TestProvider oauth2Provider;
  @Autowired private UserJpaRepository users;
  @Autowired private SocialAccountLogin socialAccountLogin;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private MeterRegistry meters;

  private final Set<Email> testEmails = new HashSet<>();

  @AfterEach
  void removeUsers() {
    testEmails.forEach(
        email -> users.findByEmail(email).ifPresent(user -> users.deleteById(user.getId())));
  }

  @ParameterizedTest
  @EnumSource(SocialProvider.class)
  void exchangesCodeAndUsesTheSameJwtLifecycleAsLocalLogin(SocialProvider provider)
      throws Exception {
    String email = newEmail();
    String metricType = "oauth_" + provider.getRegistrationId();
    double beforeSuccess = loginCount(metricType, "success");
    double beforeInvalid = loginCount("oauth_unknown", "fail");
    String code = signIn(provider, email);
    assertThat(loginCount(metricType, "success")).isEqualTo(beforeSuccess);

    MvcResult result =
        mockMvc
            .perform(exchange(code))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tokenType").value("Bearer"))
            .andExpect(jsonPath("$.user.email").value(email))
            .andExpect(jsonPath("$.refreshToken").doesNotExist())
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")))
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Path=/api/auth")))
            .andReturn();
    String access = body(result).get("accessToken").asText();
    Cookie refresh = result.getResponse().getCookie(AuthCookieHelper.REFRESH_TOKEN_COOKIE);
    assertThat(refresh).isNotNull();
    assertThat(loginCount(metricType, "success")).isEqualTo(beforeSuccess + 1);
    mockMvc
        .perform(exchange(code))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH_OAUTH2_INVALID_CODE"));
    assertThat(loginCount("oauth_unknown", "fail")).isEqualTo(beforeInvalid + 1);

    mockMvc
        .perform(get("/api/notifications").header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
        .andExpect(status().isOk());
    MvcResult rotated =
        mockMvc
            .perform(post("/api/auth/reissue").cookie(refresh))
            .andExpect(status().isOk())
            .andReturn();
    Cookie nextRefresh = rotated.getResponse().getCookie(AuthCookieHelper.REFRESH_TOKEN_COOKIE);
    String nextAccess = body(rotated).get("accessToken").asText();
    assertThat(nextRefresh).isNotNull();
    assertThat(nextRefresh.getValue()).isNotEqualTo(refresh.getValue());
    mockMvc
        .perform(
            post("/api/auth/logout")
                .cookie(nextRefresh)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + nextAccess))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(
            get("/api/notifications").header(HttpHeaders.AUTHORIZATION, "Bearer " + nextAccess))
        .andExpect(status().isUnauthorized());
    mockMvc
        .perform(post("/api/auth/reissue").cookie(nextRefresh))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void rejectsLocalPasswordLoginForSocialOnlyUser() throws Exception {
    String email = newEmail();
    signIn(SocialProvider.KAKAO, email);

    mockMvc
        .perform(
            post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                {"email":"%s","password":"Password1!"}
                """
                        .formatted(email)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("AUTH_SOCIAL_ACCOUNT_ONLY"));
  }

  @Test
  void hardDeletionRemovesBothLinksAndInvalidatesOutstandingCode() throws Exception {
    String email = newEmail();
    signIn(SocialProvider.GOOGLE, email);
    String pendingCode = signIn(SocialProvider.KAKAO, email);
    UUID userId = users.findByEmail(Email.to(email)).orElseThrow().getId();
    assertThat(linkCount(userId)).isEqualTo(2);

    mockMvc
        .perform(delete("/api/users/hard/{userId}", userId).with(authAdmin(UUID.randomUUID())))
        .andExpect(status().isNoContent());

    assertThat(users.findById(userId)).isEmpty();
    assertThat(linkCount(userId)).isZero();
    mockMvc
        .perform(exchange(pendingCode))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("AUTH_OAUTH2_WITHDRAWN_ACCOUNT"));
  }

  @Test
  void refusesUnverifiedEmailAndReportsProviderFailure() throws Exception {
    String email = newEmail();
    var start = start(SocialProvider.KAKAO);
    String providerCode = oauth2Provider.authorizationCode(email, false, null);
    double before = loginCount("oauth_kakao", "fail");

    mockMvc
        .perform(
            get("/login/oauth2/code/kakao")
                .cookie(start.cookie())
                .param("state", start.state())
                .param("code", providerCode))
        .andExpect(redirectedUrl(FAILURE + "?error=AUTH_OAUTH2_EMAIL_NOT_VERIFIED"))
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));

    assertThat(users.findByEmail(Email.to(email))).isEmpty();
    assertThat(loginCount("oauth_kakao", "fail")).isEqualTo(before + 1);
  }

  @Test
  void refusesAutomaticLinkingToLocalPasswordAccount() throws Exception {
    String email = newEmail();
    User local = users.save(User.create("로컬 사용자", Email.to(email), Password.to("encoded")));
    var start = start(SocialProvider.KAKAO);
    String providerCode = oauth2Provider.authorizationCode(email, true, start.nonce());
    double before = loginCount("oauth_kakao", "fail");

    mockMvc
        .perform(
            get("/login/oauth2/code/kakao")
                .cookie(start.cookie())
                .param("state", start.state())
                .param("code", providerCode))
        .andExpect(redirectedUrl(FAILURE + "?error=AUTH_OAUTH2_LOCAL_ACCOUNT_CONFLICT"))
        .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));

    assertThat(linkCount(local.getId())).isZero();
    assertThat(loginCount("oauth_kakao", "fail")).isEqualTo(before + 1);
  }

  @Test
  void rejectsWrongStateAndTamperedCookieWithoutCreatingSession() throws Exception {
    var start = start(SocialProvider.GOOGLE);
    String email = newEmail();
    String providerCode = oauth2Provider.authorizationCode(email, true, start.nonce());
    double before = loginCount("oauth_google", "fail");

    MvcResult wrongState =
        mockMvc
            .perform(
                get("/login/oauth2/code/google")
                    .cookie(start.cookie())
                    .param("state", "wrong")
                    .param("code", providerCode))
            .andExpect(redirectedUrl(FAILURE + "?error=AUTH_OAUTH2_INVALID_CODE"))
            .andReturn();
    assertThat(wrongState.getRequest().getSession(false)).isNull();

    String value = start.cookie().getValue();
    int offset = value.length() / 2;
    char replacement = value.charAt(offset) == 'A' ? 'B' : 'A';
    Cookie tampered =
        new Cookie(
            start.cookie().getName(),
            value.substring(0, offset) + replacement + value.substring(offset + 1));
    mockMvc
        .perform(
            get("/login/oauth2/code/google")
                .cookie(tampered)
                .param("state", start.state())
                .param("code", providerCode))
        .andExpect(redirectedUrl(FAILURE + "?error=AUTH_OAUTH2_INVALID_CODE"));
    assertThat(users.findByEmail(Email.to(email))).isEmpty();
    assertThat(loginCount("oauth_google", "fail")).isEqualTo(before + 2);
  }

  @Test
  void refusesUnsupportedProviderAndBlankExchangeCode() throws Exception {
    double before = loginCount("oauth_unknown", "fail");
    mockMvc
        .perform(get("/oauth2/authorization/unsupported"))
        .andExpect(redirectedUrl(FAILURE + "?error=AUTH_OAUTH2_UNSUPPORTED_PROVIDER"));
    assertThat(loginCount("oauth_unknown", "fail")).isEqualTo(before + 1);
    mockMvc.perform(exchange(" ")).andExpect(status().isBadRequest());
  }

  @Test
  void concurrentRegistrationsWithSameEmailShareOneUser() throws Exception {
    String email = newEmail();
    var google = new Profile(SocialProvider.GOOGLE, email, email, true, "독자");
    var kakao = new Profile(SocialProvider.KAKAO, email, email, true, "독자");
    var ready = new CountDownLatch(2);
    var start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> loginTogether(google, ready, start));
      var second = executor.submit(() -> loginTogether(kakao, ready, start));
      try {
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      } finally {
        start.countDown();
      }
      UUID userId = first.get(10, TimeUnit.SECONDS);
      assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(userId);
      assertThat(linkCount(userId)).isEqualTo(2);
    }
  }

  private UUID loginTogether(Profile profile, CountDownLatch ready, CountDownLatch start)
      throws InterruptedException {
    ready.countDown();
    start.await();
    return socialAccountLogin.login(profile);
  }

  private AuthorizationStart start(SocialProvider provider) throws Exception {
    MvcResult result =
        mockMvc
            .perform(get("/oauth2/authorization/{provider}", provider.getRegistrationId()))
            .andExpect(status().is3xxRedirection())
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")))
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("SameSite=Lax")))
            .andExpect(
                header().string(HttpHeaders.SET_COOKIE, containsString("Path=/login/oauth2/code")))
            .andReturn();
    assertThat(result.getRequest().getSession(false)).isNull();
    String redirect = result.getResponse().getRedirectedUrl();
    String state = queryParam(redirect, "state");
    assertThat(state).isNotBlank();
    Cookie requestCookie = result.getResponse().getCookie("oauth2_request");
    assertThat(requestCookie).isNotNull();
    String nonce = queryParam(redirect, "nonce");
    if (provider == SocialProvider.GOOGLE) {
      assertThat(nonce).isNotBlank();
      assertThat(queryParam(redirect, "code_challenge_method")).isEqualTo("S256");
    }
    return new AuthorizationStart(requestCookie, state, nonce);
  }

  private String signIn(SocialProvider provider, String email) throws Exception {
    var start = start(provider);
    String providerCode = oauth2Provider.authorizationCode(email, true, start.nonce());
    MvcResult callback =
        mockMvc
            .perform(
                get("/login/oauth2/code/{provider}", provider.getRegistrationId())
                    .cookie(start.cookie())
                    .param("state", start.state())
                    .param("code", providerCode))
            .andExpect(status().is3xxRedirection())
            .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")))
            .andReturn();
    assertThat(callback.getRequest().getSession(false)).isNull();
    assertThat(callback.getResponse().getRedirectedUrl())
        .matches(CALLBACK.replace(".", "\\.") + "\\?code=[A-Za-z0-9_-]{43}");
    return queryParam(callback.getResponse().getRedirectedUrl(), "code");
  }

  private String queryParam(String uri, String name) {
    String value = UriComponentsBuilder.fromUriString(uri).build().getQueryParams().getFirst(name);
    return value == null ? null : URLDecoder.decode(value, StandardCharsets.UTF_8);
  }

  private MockHttpServletRequestBuilder exchange(String code) {
    return post("/api/auth/oauth2/token")
        .contentType(MediaType.APPLICATION_JSON)
        .content(objectMapper.writeValueAsString(Map.of("code", code)));
  }

  private JsonNode body(MvcResult result) throws Exception {
    return objectMapper.readTree(result.getResponse().getContentAsString());
  }

  private double loginCount(String type, String result) {
    return meters.counter("deokhugam.auth.login", "type", type, "result", result).count();
  }

  private String newEmail() {
    String value = "oauth-" + UUID.randomUUID() + "@example.com";
    testEmails.add(Email.to(value));
    return value;
  }

  private int linkCount(UUID userId) {
    return jdbc.queryForObject(
        "select count(*) from user_social_accounts where user_id = ?", Integer.class, userId);
  }

  private record AuthorizationStart(Cookie cookie, String state, String nonce) {}

  @TestConfiguration(proxyBeanMethods = false)
  static class ProviderConfig {
    @Bean
    OAuth2TestProvider oauth2TestProvider(ObjectMapper mapper) throws IOException, JOSEException {
      return new OAuth2TestProvider(mapper);
    }

    @Bean
    @Primary
    ClientRegistrationRepository localClientRegistrations(
        @Qualifier("clientRegistrationRepository") ClientRegistrationRepository production,
        OAuth2TestProvider provider) {
      return new InMemoryClientRegistrationRepository(
          provider.localRegistration(production.findByRegistrationId("google")),
          provider.localRegistration(production.findByRegistrationId("kakao")));
    }
  }
}
