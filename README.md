# 덕후감 v2.0

도서 리뷰 플랫폼 **덕후감**의 백엔드 아키텍처를 인증·캐시·동시성·배치·비동기 이벤트·검색 6개 축으로 고도화하고, **동일 조건 Before/After 실측과 장애 주입**으로 검증한 Java 21 / Spring Boot REST API 저장소입니다.

> [트러블슈팅 블로그](https://winlike-dev.github.io/projects/deokhugam-v2/) · [측정 기준 및 리포트 목차(00)](docs/performance/00-methodology.md) · [v1.0 원본 팀 레포](https://github.com/sb14-Odeok/sb14-deokhugam-Odeok) · [`v1.0-team` 태그](https://github.com/WinLike-dev/deokhugam-v2/tree/v1.0-team)

**핵심 정합성 결과 (환경 무관)**: 위조·IDOR 6건 전건 `401`/`403` 차단 · 작성자 활동 점수 Lost Update `75% → 0%` · 배치 중간 실패 재시작 누락·중복 `0건` · 브로커 중단 중 쓰기 `10/10` 성공

> [!NOTE]
> **검증 환경 및 범위**
> - **기여 범위**: **v1.0**(4인 팀 · Book 도메인 및 관측/부하테스트 인프라 주도) 히스토리를 보존하고, **v2.0**은 번들 SPA를 분리해 무상태 API 서버로 단독 고도화했습니다. AI 코딩 에이전트로 구현 속도를 높이되, 계측·장애 재현과 보안·정합성 결함 검증(OAuth2 기존 계정 자동 연동 차단, 좋아요 토글이 동시 커밋된 `comment_count`를 덮어쓰는 Lost Update 수정)은 직접 확인하고 회귀 테스트로 고정했습니다.
> - **측정 환경**: M2 로컬 단일 머신(앱·k6는 호스트 실행, 인프라만 Docker Compose) · 합성 `large` 시드 90만 행(`users` 5만, `books` 5만, `reviews` 20만, `review_likes` 40만, `comments` 20만) · HikariCP 풀 10(기본값) · 단일 Kafka 브로커(`RF=1`) · 단일 ES 노드.

---

## 시스템 아키텍처

```mermaid
flowchart LR
    Client["Client / k6"] --> API["Spring Boot API<br/>(Security · JWT · RBAC)"]
    PG[("PostgreSQL 15<br/>원천 DB · Outbox · Batch 메타")]
    Redis["Redis 7<br/>캐시 · RTR/Blacklist · Redisson 락"]

    subgraph Search["검색 경로"]
        CB["Resilience4j<br/>Circuit Breaker"]
        ES["Elasticsearch 8<br/>(Nori 한국어 분석)"]
    end

    subgraph Async["비동기 이벤트"]
        Relay["Outbox Relay<br/>(FOR UPDATE SKIP LOCKED)"]
        Kafka["Kafka KRaft<br/>(멱등 소비 · .DLT)"]
    end

    API -->|캐시 · 인증 · 락| Redis
    API -->|도메인 쓰기 + Outbox 단일 TX| PG
    API --> CB
    CB -->|정상| ES
    CB -.->|장애 시 QueryDSL 폴백| PG
    PG --> Relay --> Kafka
    Kafka -->|증분 동기화| ES
    Kafka -->|알림 · 활동 점수| PG
    Batch["Spring Batch 6<br/>(Chunk · Keyset · Alias Swap)"] --> PG
    Batch --> ES
    Prom["Prometheus · Grafana"] -.->|scrape| API
```

- **읽기/검색**: 대시보드·상세 조회는 Redis 캐시(단일 인스턴스 JVM Single-Flight + 멀티 인스턴스 `SET NX` 락·TTL jitter + Lua 소유자 검증), 검색은 Elasticsearch + Nori로 처리하며 ES 장애 시 Circuit Breaker가 QueryDSL로 우회합니다.
- **쓰기/이벤트**: 도메인 쓰기와 Outbox 이벤트를 한 DB 트랜잭션에 커밋하고, 앱 내 `@Scheduled` 릴레이가 Kafka로 발행합니다. 소비자는 `processed_events`로 중복 소비를 차단하고 실패 메시지는 `.DLT`로 격리합니다.
- **청크 배치**: `JobRepository` 체크포인트 + Keyset Paging + Chunk 커밋으로 중단 지점부터 재시작합니다.

---

## 핵심 문제 해결 요약

성능 수치는 `large` 시드 로컬 k6 실측(04-2 마감·정리 배치는 측정용 데이터 추가), 보안·멱등성은 Testcontainers 통합 테스트 결과입니다. 측정표와 판단 근거는 각 리포트에 있습니다.

| 영역 | 문제 (Why) | 해결 | 핵심 변화 (Before → After) | 리포트 |
| :--- | :--- | :--- | :--- | :---: |
| **인증·보안** | v1.0 헤더 식별의 위조·IDOR 취약점, AI 초안의 OAuth2 기존 계정 자동 연동 위험 | Spring Security 7 + JWT(HS256) + Redis Lua RTR + Access Blacklist + RBAC, OAuth2 자동 연동 차단 | 재현 취약점 6건 전건 `401`/`403` 차단 · 로그아웃/재사용 즉시 무효화 | [01](docs/performance/01-auth-security-audit.md) |
| **캐시·스탬피드** | 대시보드·상세 동시 조회 병목과 동시 만료 시 DB 커넥션 풀 고갈 | Redis Look-Aside + Single-Flight + `SET NX`/TTL jitter + Lua `STORE_IF_OWNER` | 정상 읽기 p95 `669 → 42ms` · 동시 만료 DB 로드 `1,304 → 160건`(-87.7%), Hikari 대기 `135 → 0` | [02](docs/performance/02-redis-cache-and-stampede.md) |
| **동시성·인덱스** | 같은 도서 동시 작성 88%(44/50) 409 실패(재시도 없음), 핫 좋아요 실패(커넥션 중첩), 파워 유저 목록 Seq Scan | `LockTemplate`(낙관적·비관적·Redisson) 동일 조건 비교 + 부분 인덱스 적용 | 동시 리뷰 50건 `2xx 6 → 50`(비관적) · 핫 좋아요 `2xx 0% → 100%`(Redisson, 원자 갱신 보완 전 측정) · 목록 SQL `22 → 0.05ms` | [03](docs/performance/03-concurrency-lock-comparison.md) |
| **청크 배치** | 49,000명 마감 건별 커밋 지연·재시작 불가, 인기 도서 전량 엔티티 로딩 힙 급증 | Spring Batch Chunk(500)·Keyset Paging·JDBC 체크포인트, 인기 도서는 SQL 집계 | 마감 `52.6 → 3.6초`(`49,005 → 119 TX`) · 실패 청크 재시작 누락·중복 `0건` · 인기 도서 힙 증가(ALL_TIME, `-Xmx1g`) `+330MB → +2MB` | [04](docs/performance/04-spring-batch-chunk-and-restart.md) |
| **Outbox·Kafka** | 동기 리스너 결합으로 쓰기 실패·커넥션 고갈, 작성자 활동 점수(`allTime`) Lost Update | Transactional Outbox(`SKIP LOCKED`) + Kafka 멱등 소비 + `.DLT`, 점수 갱신은 사용자 키 파티션 + 행 락(`FOR UPDATE`) | 혼합 쓰기(100 VU) `2xx 0 → 23,683건` · 별도 `lost_update`(20 VU) 유실 `75% → 0%` · 브로커 중단 쓰기 `10/10` 후 4초 복구 | [05](docs/performance/05-outbox-kafka-eda.md) |
| **검색·장애 우회** | QueryDSL `LIKE` 풀스캔 지연과 형태소·조사 미매칭, 검색 엔진 단일 장애점 | Elasticsearch 8 + Nori + Kafka 증분 동기화 + Alias Swap 재색인 + Circuit Breaker 폴백 | 검색 p99 `22.9 → 0.13초` · 샘플 질의 10건 매칭 `2 → 10` · PG 반환 튜플 `1.5억 → 5.2만` · ES 중단 시 QueryDSL 우회 `5xx 0건` | [06](docs/performance/06-elasticsearch-nori-search.md) |

### 트레이드오프 및 확인된 한계
- **배치 실행 시간 증가 구간**: 인기 리뷰 합계는 기존과 동일하고, 알림 정리는 단일 DELETE를 청크 분할·메타데이터 기록하는 비용으로 느려졌으며, 탈퇴 정리는 기존 20명에서 **1,000명의 연관 데이터를 실제 삭제**하도록 처리 범위를 복구하면서 시간이 늘었습니다([04](docs/performance/04-spring-batch-chunk-and-restart.md)).
- **검색 폴백 중 성능 저하**: ES 중단 중 QueryDSL 폴백으로 `5xx 0건` 가용성은 지켰지만, 처리량은 v1 `LIKE` 수준으로 급감했습니다(전체 실행 p99 `2.4초`·최대 `8.4초`). 폴백 경로의 Bulkhead 등 동시성 제한은 아직 적용하지 않았습니다.
- **인덱스 회고**: 캐시를 먼저 도입한 뒤 파워 유저 목록의 인덱스 누락을 발견해 보완했습니다. 현재도 `COUNT` 쿼리 2건은 Seq Scan(`16.5ms`·`15.9ms`)이 남아 있습니다([03](docs/performance/03-concurrency-lock-comparison.md)).
- **인증·미측정 한계**: Refresh 재사용 감지 시 해당 패밀리 키를 즉시 삭제하지만, 이미 발급된 Access 토큰은 만료(15분)까지 유효합니다. 또한 PostgreSQL `pg_trgm` GIN 인덱스 비교, Outbox → ES 최종 반영 지연(End-to-End Lag) p95, 검색 정밀도(재현율만 측정)는 아직 측정하지 않았습니다.

---

## 기술 스택

**Backend**

![Java 21](https://img.shields.io/badge/Java_21-ED8B00?style=flat-square)
![Spring Boot 4.1](https://img.shields.io/badge/Spring_Boot_4.1-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![Spring Security 7](https://img.shields.io/badge/Spring_Security_7-6DB33F?style=flat-square&logo=springsecurity&logoColor=white)
![Spring Data JPA](https://img.shields.io/badge/Spring_Data_JPA-6DB33F?style=flat-square)
![QueryDSL](https://img.shields.io/badge/QueryDSL-0769AD?style=flat-square)
![Spring Batch 6](https://img.shields.io/badge/Spring_Batch_6-6DB33F?style=flat-square)
![Resilience4j](https://img.shields.io/badge/Resilience4j-4B8BBE?style=flat-square)

**Data · Messaging · Search**

![PostgreSQL 15](https://img.shields.io/badge/PostgreSQL_15-4169E1?style=flat-square&logo=postgresql&logoColor=white)
![Flyway](https://img.shields.io/badge/Flyway-CC0200?style=flat-square&logo=flyway&logoColor=white)
![Redis 7](https://img.shields.io/badge/Redis_7-DC382D?style=flat-square&logo=redis&logoColor=white)
![Redisson](https://img.shields.io/badge/Redisson-DC382D?style=flat-square)
![Apache Kafka](https://img.shields.io/badge/Apache_Kafka-231F20?style=flat-square&logo=apachekafka&logoColor=white)
![Elasticsearch 8](https://img.shields.io/badge/Elasticsearch_8-005571?style=flat-square&logo=elasticsearch&logoColor=white)

**Observability · Infra**

![Prometheus](https://img.shields.io/badge/Prometheus-E6522C?style=flat-square&logo=prometheus&logoColor=white)
![Grafana](https://img.shields.io/badge/Grafana-F46800?style=flat-square&logo=grafana&logoColor=white)
![Micrometer](https://img.shields.io/badge/Micrometer-1B1F23?style=flat-square)
![Docker Compose](https://img.shields.io/badge/Docker_Compose-2496ED?style=flat-square&logo=docker&logoColor=white)
![GitHub Actions](https://img.shields.io/badge/GitHub_Actions-2088FF?style=flat-square&logo=githubactions&logoColor=white)

**Test · Quality**

![JUnit 5](https://img.shields.io/badge/JUnit_5-25A162?style=flat-square&logo=junit5&logoColor=white)
![Testcontainers](https://img.shields.io/badge/Testcontainers-2496ED?style=flat-square)
![k6](https://img.shields.io/badge/k6-7D64FF?style=flat-square&logo=k6&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-02303A?style=flat-square&logo=gradle&logoColor=white)
![Spotless](https://img.shields.io/badge/Spotless-3B5998?style=flat-square)

---

## 상세 흐름 · 실행 · 운영 설정 (접기)

<details>
<summary><strong>핵심 시퀀스 다이어그램 (Redis Lua RTR · Outbox 멱등 소비)</strong></summary>

### Redis Lua RTR (Refresh Token 재사용 탐지)

```mermaid
sequenceDiagram
    participant C as Client
    participant A as AuthService
    participant R as Redis (Lua 원자 실행)
    C->>A: POST /api/auth/reissue (Refresh 쿠키)
    A->>A: Refresh JWT 검증 후 새 Access·Refresh 서명 (familyId 유지)
    A->>R: ROTATE(familyId, oldJti → newJti)
    alt 패밀리 현재 jti == oldJti
        R->>R: jti 교체 + oldJti를 used로 기록(잔여 TTL)
        R-->>A: 1 ROTATED
        A-->>C: 200 (Access 본문 + Refresh Set-Cookie)
    else oldJti가 이미 used (탈취 재사용)
        R->>R: 패밀리 키 삭제 (최신 Refresh도 무효)
        R-->>A: -1 REUSE_DETECTED
        A-->>C: 401 AUTH_TOKEN_REUSE_DETECTED + 쿠키 만료
    else 탈퇴 폐기 기준 존재 또는 jti 불일치
        R-->>A: 0 INVALID
        A-->>C: 401 AUTH_INVALID_TOKEN
    end
```

### Transactional Outbox + 멱등 Consumer

```mermaid
sequenceDiagram
    participant A as API Service
    participant PG as PostgreSQL
    participant R as Outbox Relay
    participant K as Kafka
    participant C as Consumer
    A->>PG: BEGIN TX - 도메인 쓰기 + outbox_events INSERT -> COMMIT
    R->>PG: SELECT ... FOR UPDATE SKIP LOCKED (PENDING)
    R->>K: Publish (key = targetUserId · reviewId · recipientId)
    R->>PG: UPDATE outbox_events SET status = PUBLISHED
    K->>C: Consume Event
    C->>PG: TX - processed_events INSERT ON CONFLICT DO NOTHING
    alt 신규 이벤트
        C->>C: 핸들러 실행 (활동 점수는 users 행 FOR UPDATE, ES 동기화는 ES upsert)
        C->>PG: COMMIT
    else 중복 전달
        C-->>C: 스킵 + duplicate 메트릭 증가
    else 핸들러 예외
        C->>PG: ROLLBACK (processed_events 포함)
        C->>K: 2회 재시도 후 .DLT 발행 + dead_letter_events 기록
    end
```

</details>

<details>
<summary><strong>로컬 실행 · 90만 행 시드 적재 · k6 재현 방법</strong></summary>

### 1. 인프라 기동 (Java 21 · Docker Compose · `jq` · k6)

```sh
cp -n .env.example .env
docker compose -f compose.yaml -f compose.v2.yaml up -d --build --wait
docker compose -f monitoring/compose.local.yaml up -d
```

- PostgreSQL `127.0.0.1:5432` · Redis `6379` · Kafka `9092` (UI `:8085`) · Elasticsearch `9201`
- Prometheus `http://localhost:9090` · Grafana `http://localhost:3000` (`admin` / `admin`)

### 2. Flyway 적용 및 시드 적재

```sh
# 1) 앱 최초 기동으로 Flyway V1~V8 적용 후 Ctrl+C 종료
./gradlew bootRun

# 2) large 시드(합계 90만 행) 적재 및 perf/seed/targets.json 생성
./perf/seed/run-seed.sh large

# 3) 앱 재기동 (로컬 admin 계정 재생성)
./gradlew bootRun
```

### 3. 초기 Elasticsearch 색인 (Alias Swap)

```sh
. ./.env
ADMIN_TOKEN=$(jq -n --arg email "$ADMIN_EMAIL" --arg password "$ADMIN_PASSWORD" \
  '{email: $email, password: $password}' | \
  curl -fsS -H "Content-Type: application/json" -d @- \
    "http://localhost:8080/api/auth/login" | jq -er .accessToken)
curl -fsS -X POST -H "Authorization: Bearer $ADMIN_TOKEN" \
  "http://localhost:8080/api/admin/batches/bookReindexJob/run" | jq -e '.[0] | select(.status == "COMPLETED")'
curl -fsS -X POST -H "Authorization: Bearer $ADMIN_TOKEN" \
  "http://localhost:8080/api/admin/batches/reviewReindexJob/run" | jq -e '.[0] | select(.status == "COMPLETED")'
```

### 4. k6 시나리오 재현 및 테스트

| 목적 | 명령 |
| :--- | :--- |
| 스모크 | `k6 run perf/k6/00-smoke.js` |
| 대시보드·도서 읽기 | `LABEL=mid k6 run perf/k6/01-dashboard-book-read.js` |
| 캐시 동시 만료 | `./perf/scripts/run-cache-stampede.sh` |
| 리뷰 작성·좋아요 경합 | `./perf/scripts/prepare-lock-contention.sh` 후 `./perf/scripts/run-lock-contention.sh <label>` |
| 쓰기 이벤트 결합 | `./perf/scripts/prepare-event-coupling.sh` 후 `./perf/scripts/run-event-coupling.sh <label>` |
| 도서·리뷰 검색 | `./perf/scripts/run-search-benchmark.sh <label>` |
| 포맷·빌드·통합 테스트 | `./gradlew spotlessApply assemble spotlessCheck test` *(Docker 필요)* |

*(항목별 환경변수 조건—예: 03 동시성 재현 시 `EVENTS_DELIVERY_MODE=in-process`—은 각 리포트의 재현 절을 참고하세요.)*

</details>

<details>
<summary><strong>런타임 롤백 스위치(Feature Switch) · 패키지 · 마이그레이션 구조</strong></summary>

### 런타임 Feature Switch

| 환경변수 | 기본값 | 전환 효과 |
| :--- | :--- | :--- |
| `OAUTH2_ENABLED` | `false` | 공급자 키 없이 기동·소셜 로그인 비활성화 |
| `CACHE_ENABLED` | `true` | `false` 시 캐시 우회(v1.0 No Cache 경로) |
| `CACHE_STAMPEDE_PROTECTION` | `true` | `false` 시 단순 TTL 캐시 동작 |
| `LOCK_BOOK_RATING_STRATEGY` | `pessimistic` | `optimistic-retry` / `pessimistic` / `redisson` 전환 |
| `LOCK_REVIEW_LIKE_STRATEGY` | `redisson` | `optimistic-retry` / `pessimistic` / `redisson` 전환 |
| `BATCH_V2_ENABLED` | `true` | `false` 시 순위 스케줄러 v1.0 경로 실행 |
| `EVENTS_DELIVERY_MODE` | `outbox-kafka` | `in-process` 시 동기 리스너 경로로 복귀(전환 전 `PENDING` Outbox 소진 필요) |
| `SEARCH_ENGINE` | `elasticsearch` | `querydsl` 시 Elasticsearch 없이 기존 검색 전환 |
| `SEARCH_FALLBACK_ENABLED` | `true` | `false` 시 ES 실패 시 폴백 없이 예외 전파 |

### 패키지 구조 (`domain → application → adapter`)

```text
src/main/java/com/sprint/deokhugam/
├── auth/           # JWT, Redis RTR/Blacklist, OAuth2
├── book/           # 도서, ISBN, S3 썸네일, 검색 포트
├── comment/        # 리뷰 댓글
├── dashboard/      # 인기 도서·인기 리뷰 (book/, review/)
├── notification/   # 댓글·좋아요·순위 알림
├── review/         # 리뷰, 좋아요, 검색
├── user/           # 회원, 파워 유저, 탈퇴 정리
└── common/         # batch, cache, lock, outbox, search, pagination, ranking, web
```

### Flyway 마이그레이션 (`V1`~`V8`)
- `V1` v1.0 스키마 · `V2` `users.role` · `V3` `oauth2_social_accounts` · `V4` 활성 리뷰 부분 유니크·파워 유저 정렬 인덱스 · `V5` Spring Batch 메타데이터 · `V6` `outbox_events` · `V7` `processed_events`·`dead_letter_events`·인기 도서 FK `ON DELETE CASCADE` 교체(FK 이름 정규화는 Flyway 콜백) · `V8` 리뷰 삭제 시 알림 CASCADE FK

</details>
