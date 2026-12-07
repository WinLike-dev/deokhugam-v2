# 인증·인가 전환 기록 (v1.0 취약점 재현 → Spring Security + JWT)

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

## 3. 전환 후 검증 결과 (`AuthIntegrationTest`)

| # | 동일 재현 시나리오 | v1.0 | PR #3 적용 후 | 비고 |
| :--- | :--- | :---: | :---: | :--- |
| 1 | 무인증 `POST /api/books` | `201` | `401 AUTH_UNAUTHORIZED` | 인증 필수 |
| 2 | 무인증/바디 `userId` 위조 `POST /api/reviews` | `201` | 무인증 `401` / 인증 시 바디 `userId` 무시 | `principal.userId()`로 강제 저장 |
| 3 | 무인증 `GET /api/notifications?userId={victim}` | `200` | `401 AUTH_UNAUTHORIZED` | 인증 후에도 본인 알림만 조회 |
| 4 | 위조 헤더 `PATCH /api/users/{victim}` | `200` | 무토큰 `401` / 타인 토큰 `403 USER_FORBIDDEN` | 헤더 스푸핑 무효화 |
| 5 | 무인증 `DELETE /api/users/hard/{victim}` | `204` | `401 AUTH_UNAUTHORIZED` | PR #4에서 `ADMIN` 전용으로 추가 제한 |
| 6 | 무인증 `DELETE /api/books/{bookId}/hard` | `204` | `401 AUTH_UNAUTHORIZED` | PR #4에서 `ADMIN` 전용으로 추가 제한 |
| 7 | 위조된 Bearer 토큰 요청 | — | `401 AUTH_INVALID_TOKEN` | 서명·타입(`access`) 검증 실패 차단 |

> PR #4에서는 Redis 기반 Refresh Token Rotation(RTR)·재사용 탐지(`deokhugam_auth_token_reuse_detected_total`), 로그아웃/탈퇴 시 Access Blacklist, `USER`/`ADMIN` RBAC 권한 매트릭스를 이어서 적용하고 이 문서에 검증 결과를 추가한다.
