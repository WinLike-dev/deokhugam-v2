# Elasticsearch + Nori 검색 어댑터

## 1. Before 실측 (QueryDSL `LIKE` 검색)

### 측정 조건

2026-12-08 KST, Apple M2 macOS 26.5.1에서 Java 21.0.13.1, k6 2.4.0, PostgreSQL 15.20, Redis 7.4.12를 사용했다. 앱은 호스트에서, PostgreSQL과 Redis는 Docker에서 실행했다. 시드는 `large`(사용자 50,000, 도서 50,000, 리뷰 200,000, 좋아요 400,000, 댓글 200,000)이고 HikariCP 풀 최대는 10이다.

검색은 `BookSearchAdapter`와 `ReviewQuerydslRepository`의 `LIKE '%키워드%'` 조건으로 실행된다. `GET /api/books`는 제목·저자·ISBN, `GET /api/reviews`는 리뷰 내용·도서 제목·작성자 닉네임을 훑는다. count 쿼리는 별도로 같은 조건을 한 번 더 센다.

### 재현율 점검 (10건)

| 대상 | 키워드 | 상태 | totalElements | content |
| --- | --- | ---: | ---: | ---: |
| books | `자바프로그래밍` | 200 | 2,500 | 20 |
| books | `자바 프로그래밍` | 200 | 0 | 0 |
| books | `스프링 부트` | 200 | 0 | 0 |
| books | `데이터베이스 설계` | 200 | 0 | 0 |
| books | `성능 튜닝` | 200 | 0 | 0 |
| books | `한빛미디어` | 200 | 0 | 0 |
| reviews | `트래픽 병목` | 200 | 40,000 | 20 |
| reviews | `자바 프로그래밍` | 200 | 0 | 0 |
| reviews | `트래픽 병목이` | 200 | 0 | 0 |
| reviews | `실행 계획을` | 200 | 0 | 0 |

10건 중 2건만 매칭됐다. 부분 문자열이 정확히 일치해야 하므로 띄어쓰기 변형과 조사가 붙은 한국어 질의는 0건이었다. `자바프로그래밍`처럼 붙여 쓴 질의만 부분 일치했다.

### k6 부하 (100 VU, warmup 5s + measure 25s, 도서 50% + 리뷰 50%)

| 항목 | 전체 | books_search | reviews_search |
| --- | ---: | ---: | ---: |
| 완료 요청 | 247 | 116 | 131 |
| RPS | 9.88 | 4.64 | 5.24 |
| 2xx | 247 | 116 | 131 |
| 4xx | 0 | 0 | 0 |
| 5xx | 0 | 0 | 0 |
| zero_hit_rate | 49% | 51% | 48% |
| 평균 (ms) | 12,467.01 | 11,591.07 | 13,242.66 |
| p50 (ms) | 11,242.30 | 10,678.12 | 12,154.75 |
| p95 (ms) | 18,545.74 | 18,171.08 | 19,128.80 |
| p99 (ms) | 22,907.74 | 18,471.96 | 23,689.41 |
| 최대 (ms) | 30,995.18 | 18,690.44 | 30,995.18 |

100 VU를 30초 유지했지만 완료 요청은 247건이었다. 전체 요청의 49%가 빈 결과였고 평균 지연은 12.5초, p99는 22.9초까지 올라갔다.

Prometheus 피크

| 지표 | 값 |
| --- | ---: |
| `hikaricp_connections_active` | 10 |
| `hikaricp_connections_pending` | 190 |
| `hikaricp_connections_acquire_seconds_max` | 25.81s |
| `hikaricp_connections_timeout_total` | 0 |
| `tomcat_threads_busy_threads` | 200 |
| `process_cpu_usage` | 15.65% |

검색 요청이 DB 커넥션 풀 10개를 모두 점유한 채 `LIKE` 스캔과 count를 실행했다. 대기 중인 커넥션 요청은 190개까지 쌓였고 최대 획득 시간은 25.81초였다.

### `pg_stat_database` 증분 (30초 측정 구간)

| 항목 | 증분 |
| --- | ---: |
| `xact_commit` | +1,422 |
| `tup_returned` | +154,045,597 |
| `tup_fetched` | +58,922,361 |
| `blks_read` | +14,388,275 |
| `blks_hit` | +164,900,011 |

247건의 검색 요청이 커밋 1,422건과 반환 튜플 1.54억 건을 만들었다. 검색 한 건이 평균 62만 개의 튜플을 읽은 셈이다.

### PostgreSQL `EXPLAIN (ANALYZE, BUFFERS)`

| 요청 | 계획 | Rows Removed by Filter | Execution Time | Buffers |
| --- | --- | ---: | ---: | --- |
| `GET /api/books` 목록 (`자바프로그래밍`) | `Seq Scan on books` | 47,500 | 38.218 ms | shared hit=2,328 read=2,222 |
| `GET /api/books` count | `Seq Scan on books` | 47,500 | 36.116 ms | shared hit=2,354 read=2,190 |
| `GET /api/reviews` 목록 (`트래픽 병목`) | `Index Scan idx_reviews_created_at_id` + `Nested Loop` | - | 0.298 ms | shared hit=160 read=11 |
| `GET /api/reviews` count | `Parallel Seq Scan` + `Parallel Hash Join` | - | 116.720 ms | shared hit=15,293 read=19,646 |

도서 검색은 5만 건을 전부 스캔하고 47,500건을 버렸다. 리뷰 목록의 0.298ms는 매칭 비중 20% 조건에서 `createdAt` 인덱스로 조기 종료된 결과다. 0건 키워드는 조기 종료할 행이 없어 인덱스를 끝까지 읽게 되며, 이 경우의 EXPLAIN은 따로 받지 않았다. 리뷰 count는 `reviews`·`books`·`users`를 병렬 해시 조인해 116.7ms가 걸렸다.

## 2. PR #12 변경 내용 (Elasticsearch 8.17.4 + Nori + Circuit Breaker Fallback)

### 컴포넌트

| 구성 | 역할 |
| --- | --- |
| `SearchExecutor` | `app.search.engine`에 따라 QueryDSL/Elasticsearch를 라우팅하고 ES 실패 시 QueryDSL로 대체 |
| `ElasticsearchBookSearchAdapter` | Nori 분석기 도서 인덱스 검색, `_score` 정렬, `search_after` |
| `ElasticsearchReviewSearchAdapter` | 리뷰 인덱스 검색, `userId`/`bookId` 필터, `_score` 정렬, `search_after` |
| `RoutingBookSearchAdapter` / `RoutingReviewSearchAdapter` | `@Primary` 포트 구현. 컨트롤러·서비스는 엔진을 모른다 |
| `SearchCursor` | ES 커서 `v1\|ELASTICSEARCH\|id\|정렬값` 인코딩. 기존 정렬값 커서(`B`, `2013-12-24`, `3`)도 그대로 읽는다 |
| `SearchIndexDefinitions` / `SearchIndexManager` | 인덱스 settings·mappings JSON과 생성/Alias 연결 유틸. PR #13 재색인에서 재사용 |
| `SearchMetrics` | `deokhugam_search_query_seconds{engine,target}`, `deokhugam_search_query_total{engine,target,fallback}` |
| `SearchConfig` | `CircuitBreakerRegistry`, `esSearch` 서킷 브레이커, Resilience4j Micrometer 바인딩 |

Spring Data `@Document`와 `ElasticsearchRepository`는 쓰지 않는다. 애플리케이션 기동 시 ES 연결과 매핑 생성을 시도하지 않도록 Boot가 자동 구성한 `ElasticsearchClient`를 직접 호출한다. ES 9.x 클라이언트가 8.17.4 서버와 통신하도록 `compatible-with=8` 헤더를 붙이고, ES 장애가 앱 전체 health를 DOWN으로 만들지 않도록 `management.health.elasticsearch.enabled=false`로 둔다.

### Nori 분석기

| 이름 | 구성 |
| --- | --- |
| `deokhugam_nori_tokenizer` | `nori_tokenizer`, `decompound_mode: mixed` |
| `deokhugam_nori_pos` | `nori_part_of_speech`, `stoptags`에 조사·접미사·기호 포함. `MM`은 제외해 `한빛미디어`의 `한`이 잘리지 않게 함 |
| `ko_nori` | `deokhugam_nori_pos` → `nori_readingform` → `lowercase` |
| `ko_ngram` | `standard` 토크나이저 + `ngram(2..6)` + `lowercase`. 필드 `search_analyzer`는 `standard` |
| `isbn_ngram` | `keyword` 토크나이저 + `ngram(2..13)` + `lowercase`. 필드 `search_analyzer`는 `keyword` |

`max_ngram_diff`는 ISBN n-gram 범위를 허용하도록 11로 둔다. 복합명사는 `자바프로그래밍` → `자바`, `프로그래밍`으로 분해되고 `트래픽 병목이` → `트래픽`, `병목`으로 조사가 제거된다.

### 도서 검색

키워드가 없으면 `match_all`, 있으면 `bool.should`에 `minimumShouldMatch=1`을 건다.

| 순위 | 쿼리 | Boost |
| ---: | --- | ---: |
| 1 | `multi_match` `title`, `author`, `publisher`, `description` (`best_fields`, `operator=AND`) | `3 / 2 / 1.5 / 1` |
| 2 | `term` on `isbn` | 4.0 |
| 3 | `match` on `isbn.ngram` | 2.0 |
| 4 | `multi_match` on `title.ngram`, `author.ngram` (`best_fields`, `operator=AND`) | 0.5 |

정렬은 `title.keyword`, `publishedDate`, `rating`, `reviewCount`, `_score` 중 하나와 `createdAt` 2차, `id` 3차 기준을 쓴다. 정렬값과 `createdAt`이 같아도 `id`로 갈라 중복·누락이 없다. `trackTotalHits`를 켜서 `totalElements`의 10,000건 상한을 없앴고, `allowPartialSearchResults(false)`와 `timedOut` 확인으로 부분 결과를 실패로 처리한다. `publishedDate`의 `search_after`는 UTC epoch millis, `date_nanos`인 `createdAt`은 epoch nanos로 넘긴다. `relevance` 커서는 히트의 `_score` 문자열을 그대로 사용해 float 정밀도 손실 없이 다음 페이지를 잇는다. QueryDSL에는 점수가 없어 `relevance`는 `createdAt` 정렬로 대체하고 커서는 `0.0`을 내려준다.

### 리뷰 검색

`userId`와 `bookId`는 `term` 필터다. 키워드는 `content^3`, `bookTitle^2`, `userNickname^1.5` `multi_match`와 `bookTitle.ngram^0.5`, `userNickname.ngram^0.5`를 `bool.should`로 묶는다.

정렬은 `createdAt`, `rating`+`createdAt`, `_score`+`createdAt`에 `id` 3차 기준을 붙인다. 검색 포트는 `likedByMe=false`로 응답을 만들고, `ReviewApplicationService`가 `requestUserId`가 있고 결과가 있을 때만 서킷 브레이커 밖에서 `CacheTransactions.read`로 좋아요 ID를 조회해 채운다. DB 지연이 `esSearch` 실패로 집계되지 않고, ES 경로의 비로그인 요청은 DB 커넥션을 쓰지 않는다.

### Circuit Breaker와 자동 Fallback

| 항목 | 값 |
| --- | --- |
| 이름 | `esSearch` |
| sliding window | 10 |
| minimum calls | 5 |
| failure rate threshold | 50% |
| wait in open state | 10s |
| half-open permitted calls | 3 |
| slow call duration | 1,500ms |
| slow call rate threshold | 80% |
| ignore exceptions | `BusinessException` |

`SearchExecutor`는 `engine=querydsl`이면 QueryDSL만 호출한다. `engine=elasticsearch`이면 ES 호출을 서킷 브레이커로 감싸고 성공 시 `engine=elasticsearch, fallback=false`를 기록한다.

`BusinessException`은 그대로 재던져 4xx 입력 오류를 회로 실패로 세지 않는다. 그 외 예외(`CallNotPermittedException` 포함)는 `fallback-enabled=true`일 때 QueryDSL을 실행하고 `engine=querydsl, fallback=true`와 warn 로그를 남긴다. `fallback-enabled=false`면 예외를 그대로 던진다.

`TaggedCircuitBreakerMetrics`를 직접 바인딩해 Prometheus에 `resilience4j_circuitbreaker_state{name="esSearch"}`를 노출한다. `resilience4j-spring-boot3` 스타터는 Spring Boot 4.1과 충돌하므로 넣지 않았다.

### 트랜잭션 경계

`BookQueryService.search`와 `ReviewApplicationService.searchReviewsByPagination`에서 `@Transactional(readOnly = true)`를 제거했다. ES 검색 경로는 DB 커넥션을 잡지 않는다. QueryDSL 경로(`BookSearchAdapter.searchPage`, `QuerydslReviewSearchAdapter.search`)만 `@Transactional(readOnly = true)`로 목록과 count를 한 트랜잭션에서 읽는다. ES 커서로 넘기던 중 Fallback이 일어나도 QueryDSL은 커서에서 정렬값만 꺼내 이어 간다.

입력 검증(도서는 `BookSearchCondition`과 `limit 1..100`, 리뷰는 `orderBy`, `direction`, `limit 1..100`, `cursor`/`after` 쌍, 커서 타입)은 ES 호출 전에 수행한다. 잘못된 요청은 400으로 끝나고 회로 상태를 바꾸지 않는다.

### 설정

| 키 | 기본값 | 의미 |
| --- | --- | --- |
| `spring.elasticsearch.uris` | `http://localhost:9201` | 검색 전용 ES (`ES_SEARCH_URIS`) |
| `spring.elasticsearch.connection-timeout` | `1s` | 연결 타임아웃 |
| `spring.elasticsearch.socket-timeout` | `2s` | 응답 타임아웃 |
| `app.search.engine` | `querydsl` | 검색 엔진 (`SEARCH_ENGINE`). PR #13에서 `elasticsearch`로 전환 |
| `app.search.fallback-enabled` | `true` | ES 실패 시 QueryDSL 대체 (`SEARCH_FALLBACK_ENABLED`) |
| `app.search.books-alias` | `deokhugam_books` | 도서 Alias (`ES_BOOKS_ALIAS`) |
| `app.search.reviews-alias` | `deokhugam_reviews` | 리뷰 Alias (`ES_REVIEWS_ALIAS`) |

애플리케이션 기본 엔진은 `querydsl`이다. PR #12는 검색 어댑터와 Fallback 기반만 추가하고, Kafka 동기화와 Batch 재색인이 붙는 PR #13에서 `elasticsearch`로 전환한다.

### 검증

`ElasticsearchSearchIntegrationTest`가 실제 `analysis-nori`가 설치된 ES 8.17.4 Testcontainers와 PostgreSQL·Redis·Kafka에서 다음을 확인한다.

| 시나리오 | 확인 |
| --- | --- |
| Nori `_analyze` | 복합명사 분해 2건, 조사 제거 2건 |
| 도서 키워드 | 띄어쓰기 복합명사, 설명, 출판사, 부분 ISBN |
| 도서 관련도 | 제목 일치 도서가 설명 일치 도서보다 상위 |
| 도서 `search_after` | `TITLE`·`PUBLISHED_DATE`·`RATING`·`REVIEW_COUNT`·`RELEVANCE` 다중 페이지 중복·누락 0건, 정렬값·`createdAt` 동률은 `id`로 구분 (ASC·DESC) |
| 리뷰 필터·키워드 | `userId`·`bookId` 필터, `트래픽 병목이`·`실행 계획을` 조사 변형 |
| 리뷰 `search_after` | `createdAt`·`rating`·`relevance` 다중 페이지 중복·누락 0건, 동률은 `id`로 구분 (ASC·DESC) |
| `likedByMe` | 로그인 사용자만 좋아요 반영, 비로그인은 `false` |
| Circuit Breaker | 없는 Alias로 5회 실패 → `CLOSED → OPEN`, `GET /api/books`·`/api/reviews` 5xx 0건 |
| Fallback 커서 | ES가 내려준 `v1` 커서로 다음 페이지 요청 중 장애 → QueryDSL이 같은 위치에서 이어 줌 |
| 메트릭 | `/actuator/prometheus`에 `deokhugam_search_query_seconds`, `deokhugam_search_query_total{fallback="true"}`, `resilience4j_circuitbreaker_state{name="esSearch"}` 노출 |
| 입력 오류 | 잘못된 `orderBy`·`cursor` 400은 회로를 열지 않음 |

3장 After k6 비교, Kafka 동기화·Batch 재색인, 장애 Fallback 실측은 PR #13에서 추가한다.