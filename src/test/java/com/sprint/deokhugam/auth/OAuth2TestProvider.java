package com.sprint.deokhugam.auth;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sprint.deokhugam.user.domain.SocialProvider;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import tools.jackson.databind.ObjectMapper;

final class OAuth2TestProvider implements AutoCloseable {

  private final Map<String, Profile> profiles = new ConcurrentHashMap<>();
  private final HttpServer server;
  private final String origin;
  private final ObjectMapper mapper;
  private final RSAKey googleKey;

  OAuth2TestProvider(ObjectMapper mapper) throws IOException, JOSEException {
    this.mapper = mapper;
    googleKey = new RSAKeyGenerator(2048).keyID("google-test-key").generate();
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    origin = "http://127.0.0.1:" + server.getAddress().getPort();
    server.createContext("/google/token", exchange -> token(exchange, SocialProvider.GOOGLE));
    server.createContext("/kakao/token", exchange -> token(exchange, SocialProvider.KAKAO));
    server.createContext("/google/userinfo", exchange -> userInfo(exchange, SocialProvider.GOOGLE));
    server.createContext("/kakao/userinfo", exchange -> userInfo(exchange, SocialProvider.KAKAO));
    server.createContext(
        "/google/jwks",
        exchange -> send(exchange, 200, new JWKSet(googleKey.toPublicJWK()).toString()));
    server.start();
  }

  ClientRegistration localRegistration(ClientRegistration original) {
    String provider = origin + "/" + original.getRegistrationId();
    var builder =
        ClientRegistration.withClientRegistration(original)
            .authorizationUri(provider + "/authorize")
            .tokenUri(provider + "/token")
            .userInfoUri(provider + "/userinfo");
    if ("google".equals(original.getRegistrationId())) {
      builder.issuerUri(provider).jwkSetUri(provider + "/jwks");
    }
    return builder.build();
  }

  String authorizationCode(String email, boolean verified, String nonce) {
    String code = UUID.randomUUID().toString();
    long kakaoId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
    profiles.put(code, new Profile(email, verified, nonce, "google-" + code, kakaoId));
    return code;
  }

  private void token(HttpExchange exchange, SocialProvider provider) throws IOException {
    Map<String, String> form = readForm(exchange);
    String code = form.get("code");
    Profile profile = code == null ? null : profiles.get(code);
    if (profile == null) {
      send(
          exchange,
          400,
          """
          {"error":"invalid_grant"}
          """);
      return;
    }
    Map<String, Object> token = new HashMap<>();
    token.put("access_token", code);
    token.put("token_type", "Bearer");
    token.put("expires_in", 300);
    if (provider == SocialProvider.GOOGLE) {
      if (!form.containsKey("code_verifier")) {
        send(
            exchange,
            400,
            """
            {"error":"invalid_grant"}
            """);
        return;
      }
      token.put("scope", "openid email profile");
      token.put("id_token", googleIdToken(profile));
    } else {
      if (!"kakao-secret".equals(form.get("client_secret"))) {
        send(
            exchange,
            400,
            """
            {"error":"invalid_client"}
            """);
        return;
      }
      token.put("scope", "account_email profile_nickname");
    }
    send(exchange, 200, mapper.writeValueAsString(token));
  }

  private void userInfo(HttpExchange exchange, SocialProvider provider) throws IOException {
    String authorization = exchange.getRequestHeaders().getFirst("Authorization");
    Profile profile =
        authorization != null && authorization.startsWith("Bearer ")
            ? profiles.get(authorization.substring(7))
            : null;
    if (profile == null) {
      send(
          exchange,
          401,
          """
          {"error":"invalid_token"}
          """);
      return;
    }

    Map<String, Object> attributes =
        switch (provider) {
          case GOOGLE ->
              Map.of(
                  "sub",
                  profile.googleId(),
                  "email",
                  profile.email(),
                  "email_verified",
                  profile.verified(),
                  "name",
                  "구글 독자");
          case KAKAO ->
              Map.of(
                  "id", profile.kakaoId(),
                  "kakao_account",
                      Map.of(
                          "email", profile.email(),
                          "is_email_valid", true,
                          "is_email_verified", profile.verified(),
                          "profile", Map.of("nickname", "카카오 독자")));
        };
    send(exchange, 200, mapper.writeValueAsString(attributes));
  }

  private String googleIdToken(Profile profile) throws IOException {
    var now = Instant.now();
    var claims =
        new JWTClaimsSet.Builder()
            .issuer(origin + "/google")
            .audience("google-client")
            .subject(profile.googleId())
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(300)))
            .claim("nonce", profile.nonce())
            .claim("email", profile.email())
            .claim("email_verified", profile.verified())
            .claim("name", "구글 독자")
            .build();
    try {
      var jwt =
          new SignedJWT(
              new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(googleKey.getKeyID()).build(),
              claims);
      jwt.sign(new RSASSASigner(googleKey));
      return jwt.serialize();
    } catch (JOSEException e) {
      throw new IOException(e);
    }
  }

  private Map<String, String> readForm(HttpExchange exchange) throws IOException {
    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    Map<String, String> parameters = new HashMap<>();
    for (String field : body.split("&")) {
      String[] pair = field.split("=", 2);
      if (pair.length == 2) {
        parameters.put(
            URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
            URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
      }
    }
    return parameters;
  }

  private void send(HttpExchange exchange, int status, String json) throws IOException {
    byte[] body = json.getBytes(StandardCharsets.UTF_8);
    try (exchange) {
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(status, body.length);
      exchange.getResponseBody().write(body);
    }
  }

  @Override
  public void close() {
    server.stop(0);
  }

  private record Profile(
      String email, boolean verified, String nonce, String googleId, long kakaoId) {}
}
