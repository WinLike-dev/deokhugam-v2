# 인증·인가 전환 기록 (v1.0 취약점 재현 → Spring Security + JWT + Redis RTR/RBAC)

## 1. v1.0 기준 취약점 재현 결과

v1.0은 `spring-security-crypto`(Argon2 해싱)와 요청 헤더(`Deokhugam-Request-User-ID`)만 사용하며, 일부 엔드포인트는 인증 검사 자체를 두지 않았다. 로컬 기동 환경(`v1.0-team` 기준 `bootJar`)에서 6개 시나리오를 직접 호출한 결과는 아래와 같다.

| # | 재현 시나리오 | v1.0 응답 | 문제점 |
| :--- | :--- | :---: | :--- |
| 1 | 무인증 `POST /api/books` | `201 Created` | 로그인 없이 도서 등록 가능 |
| 2 | 무인증 + 타인 `userId` 바디 위조 `POST /api/reviews` | `201 Created` | 요청 바디의 `userId`를 신뢰해 타인 명의로 리뷰 생성 |
| 3 | 무인증 `GET /api/notifications?userId={victimId}` | `200 OK` | 쿼리 파라미터 변경만으로 타인 알림 열람(IDOR) |
| 4 | 위조 헤더 `Deokhugam-Request-User-ID: {victimId}` `PATCH /api/users/{victimId}` | `200 OK` | UUID만 알면 타인 프로필 수정·탈퇴 가능 |
| 5 | 무인증 `DELETE /api/users/hard/{victimId}` | `204 No Content` | 인증·권한 검사 없이 타인 계정과 연관 데이터 영구 삭제 |
| 6 | 무인증 `DELETE /api/books/{bookId}/hard` | `204 No Content` | 인증·권한 검사 없이 도서 영구 삭제 |

## 2. PR #3 적용 내용 (Spring Security 7 + Nimbus HS256 JWT)

- `SecurityFilterChain`(STATELESS) + `JwtAuthenticationFilter` 도입, Access Token(`Authorization: Bearer`, 15분)과 Refresh Token(`HttpOnly; SameSite=Lax; Path=/api/auth` 쿠키, 7일) 발급(`/api/auth/login`)
- 레거시 `Deokhugam-Request-User-ID` 헤더 리졸버(`RequestArgumentResolver`), 바디 `userId`·알림 쿼리 `userId` 신뢰, 미호환 v1.0 번들 SPA 제거
- 모든 보호 엔드포인트의 요청자 식별을 `@AuthenticationPrincipal AuthPrincipal`로 강제하고, `users.role`(`USER`/`ADMIN`) 컬럼(`V2__add_user_role.sql`) 추가

## 3. PR #4 적용 내용 (Redis RTR·재사용 탐지 + Access Blacklist + RBAC)

- **원자적 RTR & 탈취 재사용 탐지(`RedisTokenStoreAdapter` Lua 스크립트)**: `POST /api/auth/reissue` 호출 시 현재 Refresh `jti`를 새 `jti`로 교체하고 이전 `jti`를 `auth:rt:used:{jti}`에 잔여 TTL 동안 기록한다. 이미 회전된 `jti`가 다시 들어오면 즉시 해당 토큰 패밀리(`auth:rt:family:{familyId}`)를 삭제하고 `deokhugam_auth_token_reuse_detected_total` 메트릭 증가 및 `event=TOKEN_REUSE_DETECTED` 경고 로그를 남긴 뒤 `401 AUTH_TOKEN_REUSE_DETECTED`를 반환한다.
- **로그아웃 및 회원 탈퇴 즉시 무효화**:
  - `POST /api/auth/logout`: 현재 Access Token `jti`를 잔여 TTL만큼 `auth:bl:{jti}` 블랙리스트에 등록하고 해당 Refresh 패밀리 삭제
  - `DELETE /api/users/{userId}`(회원 탈퇴): 사용자의 모든 Refresh 패밀리 삭제 + `auth:revoked-before:{userId}` 기준 시각 기록으로 다중 기기의 활성 Access Token까지 즉시 `401` 차단
  - `DELETE /api/users/hard/{userId}`도 대상의 모든 세션을 폐기하며, Redis 폐기 실패 시 DB 삭제를 롤백한다.
  - 세션 저장·회전·전체 폐기는 Redis Lua에서 폐기 상태와 함께 처리한다. 초 단위 JWT `iat`와 폐기 시각이 같아도 차단하며, JWT `exp` 이후에는 만료 유예를 허용하지 않는다.
- **`USER` / `ADMIN` RBAC 매트릭스**: 도서 수정·논리/영구 삭제, 리뷰·댓글·사용자 영구 삭제(`/hard`), `/api/admin/**`, 운영 `/actuator/prometheus`를 `ROLE_ADMIN` 전용으로 제한

## 4. 전환 후 검증 결과 (`AuthIntegrationTest`, PostgreSQL + Redis Testcontainers)

| # | 검증 시나리오 | v1.0 | PR #3 ~ #4 적용 후 | 관측 지표 / 비고 |
| :--- | :--- | :---: | :---: | :--- |
| 1 | 무인증 `POST /api/books` | `201` | `401 AUTH_UNAUTHORIZED` | 인증 필수 |
| 2 | 무인증/바디 `userId` 위조 `POST /api/reviews` | `201` | 무인증 `401` / 인증 시 바디 무시 | `principal.userId()` 강제 |
| 3 | 무인증 `GET /api/notifications?userId={victim}` | `200` | `401 AUTH_UNAUTHORIZED` | 본인 알림만 조회 |
| 4 | 위조 헤더 `PATCH /api/users/{victim}` | `200` | 무토큰 `401` / 타인 토큰 `403 USER_FORBIDDEN` | 헤더 스푸핑 무효화 |
| 5 | 일반 `USER`의 도서 수정·삭제 / 전 도메인 `hard` 삭제 | `200`/`204` | `403 AUTH_FORBIDDEN` | `ADMIN`만 `200`/`204` 허용 |
| 6 | 로그아웃 직후 기존 Access·Refresh 사용 | — | `401 AUTH_INVALID_TOKEN` | Redis `auth:bl:{jti}` 즉시 차단 |
| 7 | 회원 탈퇴 직후 다른 기기 Access·Refresh 사용 | — | `401 AUTH_INVALID_TOKEN` | `auth:revoked-before:{userId}` 즉시 차단 |
| 8 | 로테이션 완료된 구 Refresh Token 재사용(탈취 시뮬레이션) | — | `401 AUTH_TOKEN_REUSE_DETECTED` → 후속 정상 토큰도 `401` | `deokhugam_auth_token_reuse_detected_total` +1, 패밀리 전체 폐기 |

추가 회귀 검증은 `RedisTokenStoreAdapterTest`(초 경계·동시 회전·탈퇴 후 세션 저장 차단), `NimbusJwtTokenProviderTest`(만료·필수 클레임·issuer, 운영 예시 키 거부), `SecurityConfigTest`·`PublicPrometheusSecurityConfigTest`(경로·메서드별 권한과 Prometheus 설정 양쪽 분기), `UserDeletionTransactionTest`(Redis 장애 시 삭제 롤백)에서 수행한다.

Redis와 DB는 분산 트랜잭션으로 묶이지 않는다. Redis 폐기 후 DB 커밋이 실패하면 세션 폐기는 유지된다. 현재 Lua 스크립트는 단일 Redis 인스턴스를 전제로 하며, 앱과 Redis의 시계 동기화 및 폐기 키 보존이 필요하다.

## 5. PR #5 검증 결과 (OAuth2 소셜 로그인)

- Google·Kakao 콜백은 60초 유효한 코드만 리다이렉트한다. 코드 교환으로 받은 JWT로 보호 API 호출, Refresh 회전, 로그아웃을 검증했다. 공급자별 로그인 성공·실패는 `deokhugam.auth.login`에 기록한다.
- Redis `GETDEL`로 만료·재사용을 차단하고, 동시 소비 요청 2건 중 1건만 성공함을 확인했다.
- 같은 사용자의 Google·Kakao 연동, 미검증·탈퇴 이메일 차단, 영구 삭제 시 연동 행 삭제를 검증했다. 소셜 전용 계정의 비밀번호 로그인은 `400 AUTH_SOCIAL_ACCOUNT_ONLY`를 반환한다.
- 공급자가 이메일을 검증했더라도 비밀번호 계정에 새 연동을 만들 수 없다. 콜백은 실패 URL에 `error=AUTH_OAUTH2_LOCAL_ACCOUNT_CONFLICT`를 붙여 리다이렉트한다. 소셜 전용 계정은 공급자를 추가할 수 있고 기존 연동으로 다시 로그인할 수 있다.
- `app.oauth2.enabled=false`에서 공급자 키 없이 기동하고 기존 인증 테스트를 통과했다.
