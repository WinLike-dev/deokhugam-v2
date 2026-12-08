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
| `app.search.engine` | `elasticsearch` | 검색 엔진 (`SEARCH_ENGINE`, `querydsl`로 즉시 롤백 가능) |
| `app.search.fallback-enabled` | `true` | ES 실패 시 QueryDSL 대체 (`SEARCH_FALLBACK_ENABLED`) |
| `app.search.books-alias` | `deokhugam_books` | 도서 Alias (`ES_BOOKS_ALIAS`) |
| `app.search.reviews-alias` | `deokhugam_reviews` | 리뷰 Alias (`ES_REVIEWS_ALIAS`) |

기본 검색 엔진은 PR #12에서 어댑터·Fallback 기반을 먼저 검증한 뒤 PR #13에서 Kafka 동기화·Batch 재색인과 함께 `elasticsearch`로 전환했다. 장애나 롤백이 필요하면 `SEARCH_ENGINE=querydsl`로 즉시 되돌릴 수 있다.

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

## 3. PR #13 변경 내용 및 After 실측 (Kafka 동기화 · Batch 무중단 재색인 · ES 장애 Fallback)

### 색인 유지 구조

| 경로 | 구성 | 동작 |
| --- | --- | --- |
| 실시간 증분 동기화 | `BookSearchSyncKafkaConsumer`(`deokhugam-es-book-sync`), `ReviewSearchSyncKafkaConsumer`(`deokhugam-es-review-sync`) | Outbox → Kafka 이벤트를 `IdempotentEventExecutor`(`processed_events`)로 멱등 소비해 ES Upsert/Delete. `BOOK_UPDATED` 시 리뷰 문서의 `bookTitle`·`bookThumbnailUrl`도 `updateByQuery`로 갱신 |
| 전량 무중단 재색인 | `bookReindexJob`, `reviewReindexJob` (`POST /api/admin/batches/{jobName}/run`, `ROLE_ADMIN`) | `prepareStep`(`{alias}_v{ts}` 스테이징 생성, `refresh_interval=-1`, 라이브 Alias 대신 `{alias}_reindexing`만 연결) → `reindexStep`(JDBC Keyset Paging + Chunk 500 Bulk `create`) → `swapAliasStep`(`refresh_interval=1s` 복원, refresh, `_aliases` 원자적 스왑, 구 인덱스 삭제). 실패 시 기존 Alias는 그대로 두고 고아 스테이징 인덱스만 정리하며, 잡은 재시작하지 않고 새 `runId`로 처음부터 돈다 |

재색인 도중의 변경은 다음처럼 처리한다.

| 상황 | 처리 |
| --- | --- |
| 배치가 읽고 지나간 행이 스왑 전에 바뀜 | 실시간 동기화가 `{alias}_reindexing`에 먼저 쓰고 라이브 Alias에 써서 스왑 시점과 겹쳐도 변경이 남는다 |
| 실시간 동기화가 먼저 쓴 문서를 배치가 다시 씀 | Bulk를 `create`로 보내 409는 건너뛴다. 최신 문서를 덮어쓰지 않는다 |
| 재색인 중 `BOOK_UPDATED` | 스테이징을 refresh한 뒤 리뷰 비정규화 필드도 `updateByQuery`로 맞춘다 |
| Alias가 사라진 상태에서 쓰기 | `require_alias=true`라 같은 이름의 일반 인덱스가 자동 생성되지 않고 실패 → Kafka 재시도 |

남는 한계: 한 Chunk를 읽고 Bulk로 쓰기 전 사이에 같은 행이 삭제되면 스테이징에 남을 수 있다(다음 재색인에서 정리). 사용자 닉네임 변경은 이벤트가 없어 리뷰 문서의 `userNickname`은 재색인 때 맞춰진다. 검색 엔진을 `elasticsearch`로 처음 켠 뒤에는 초기 전량 재색인을 한 번 실행해야 한다.

### 초기 전량 재색인 및 Alias Swap 실측 (`large` 시드)

2026-12-08 KST, 동일한 `large` 시드(활성 도서 50,000건, 활성 리뷰 200,000건)와 로컬 Elasticsearch 8.17.4 + `analysis-nori`(`127.0.0.1:9201`, 힙 512MB)에서 Admin API로 재색인 잡을 실행했다.

| 잡 | readCount | writeCount | skipCount | 소요 시간 | 처리 속도 | 결과 Alias 대상 인덱스 |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| `bookReindexJob` (초기) | 50,000 | 50,000 | 0 | 9.64s | 5,187 docs/s | `deokhugam_books_v20261208083739609` |
| `reviewReindexJob` (초기) | 200,000 | 200,000 | 0 | 24.74s | 8,084 docs/s | `deokhugam_reviews_v20261208083749241` |
| `bookReindexJob` (2차 스왑) | 50,000 | 50,000 | 0 | 14.23s | 3,514 docs/s | `deokhugam_books_v20261208083937594` (구 인덱스 자동 삭제) |

ES `_analyze` 및 단건 `_search` 내부 `took` 확인:

| API | 인덱스 | 질의 | 결과 |
| --- | --- | --- | --- |
| `_analyze` (`ko_nori`) | `deokhugam_books` | `자바프로그래밍` | `['자바', '프로그래밍']` |
| `_analyze` (`ko_nori`) | `deokhugam_books` | `자바 프로그래밍` | `['자바', '프로그래밍']` |
| `_analyze` (`ko_nori`) | `deokhugam_books` | `한빛미디어` | `['한', '빛', '미디어']` |
| `_analyze` (`ko_nori`) | `deokhugam_reviews` | `트래픽 병목이` | `['트래픽', '병목', '병', '목']` |
| `_analyze` (`ko_nori`) | `deokhugam_reviews` | `실행 계획을` | `['실행', '계획']` |
| `_search` (`track_total_hits=true`) | `deokhugam_books` | `자바 프로그래밍` | `took=5ms`, `total=2,500` |
| `_search` (`track_total_hits=true`) | `deokhugam_books` | `성능 튜닝` | `took=7ms`, `total=50,000` |
| `_search` (`track_total_hits=true`) | `deokhugam_reviews` | `트래픽 병목이` | `took=34ms`, `total=40,000` |
| `_search` (`track_total_hits=true`) | `deokhugam_reviews` | `실행 계획을` | `took=17ms`, `total=40,000` |

### 재현율 Before vs After (10건)

| 대상 | 키워드 | Before (`ILIKE`) | After (ES + Nori) | 변화 |
| --- | --- | ---: | ---: | --- |
| books | `자바프로그래밍` | 2,500 | 2,500 | 유지 |
| books | `자바 프로그래밍` | 0 | 2,500 | 복합명사 분해로 복구 |
| books | `스프링 부트` | 0 | 2,500 | 복합명사 분해로 복구 |
| books | `데이터베이스 설계` | 0 | 2,500 | 복합명사 분해로 복구 |
| books | `성능 튜닝` | 0 | 50,000 | `description` 색인으로 복구 |
| books | `한빛미디어` | 0 | 5,001 | `publisher` 색인으로 복구 |
| reviews | `트래픽 병목` | 40,000 | 40,000 | 유지 |
| reviews | `자바 프로그래밍` | 0 | 40,000 | 복합명사 분해로 복구 |
| reviews | `트래픽 병목이` | 0 | 40,000 | 조사 제거로 복구 |
| reviews | `실행 계획을` | 0 | 40,000 | 조사 제거로 복구 |

10건 중 2건 매칭(20%)에서 10건 전량 매칭(100%)으로 개선됐다.

### k6 부하 Before vs After (100 VU, warmup 5s + measure 25s, 도서 50% + 리뷰 50%)

| 항목 | Before (QueryDSL `LIKE`) | After (ES + Nori) | 변화 |
| --- | ---: | ---: | ---: |
| 전체 완료 요청 | 247 | 45,434 | 183.9배 |
| 전체 RPS | 9.88 | 1,817.36 | 183.9배 |
| 2xx / 4xx / 5xx | 247 / 0 / 0 | 45,434 / 0 / 0 | 오류 0건 유지 |
| `zero_hit_rate` | 49% | 0% | -49%p |
| 평균 지연 (ms) | 12,467.01 | 54.77 | -99.56% |
| p50 지연 (ms) | 11,242.30 | 46.40 | -99.59% |
| p95 지연 (ms) | 18,545.74 | 96.08 | -99.48% |
| p99 지연 (ms) | 22,907.74 | 131.52 | -99.43% |
| 최대 지연 (ms) | 30,995.18 | 195.49 | -99.37% |

엔드포인트별 After 상세:

| 항목 | `books_search` | `reviews_search` |
| --- | ---: | ---: |
| 완료 요청 / RPS | 22,853 / 914.12 | 22,581 / 903.24 |
| `zero_hit_rate` | 0% | 0% |
| 평균 / p50 (ms) | 54.38 / 45.99 | 55.17 / 46.76 |
| p95 / p99 / 최대 (ms) | 95.76 / 131.49 / 193.77 | 96.58 / 131.55 / 195.49 |

### DB 부하 및 Prometheus 지표 Before vs After

| 지표 | Before (QueryDSL `LIKE`) | After (ES + Nori) | 변화 |
| --- | ---: | ---: | ---: |
| `hikaricp_connections_active` 피크 | 10 | 1 | -90.0% (배경 폴링만 점유) |
| `hikaricp_connections_pending` 피크 | 190 | 0 | -100% |
| `hikaricp_connections_acquire_seconds_max` | 25.81s | 0.003s | -99.99% |
| `process_cpu_usage` 피크 | 15.65% | 43.24% | 184배 처리량에 따른 CPU 사용 |
| `pg_stat_database` `xact_commit` 증분 | +1,422 | +189 | -86.7% |
| `pg_stat_database` `tup_returned` 증분 | +154,045,597 | +51,957 | -99.97% |
| `pg_stat_database` `tup_fetched` 증분 | +58,922,361 | +7,063 | -99.99% |
| `pg_stat_database` `blks_read` 증분 | +14,388,275 | +1,316 | -99.99% |
| `pg_stat_database` `blks_hit` 증분 | +164,900,011 | +74,629 | -99.95% |
| `deokhugam_search_query_total` (`engine="elasticsearch"`, `fallback="false"`) | - | books 25,302 / reviews 24,965 | ES 전량 처리 |
| `resilience4j_circuitbreaker_state{name="esSearch"}` | - | `closed=1.0`, `open=0.0` | 정상 유지 |

비로그인 ES 검색 경로에서 DB 트랜잭션을 열지 않도록 분리했기 때문에, 처리량이 183.9배 늘어난 100 VU 부하에서도 HikariCP 대기는 0, PostgreSQL 튜플 스캔은 99.97% 감소했다.

### ES 컨테이너 중단 장애 Fallback 및 자동 복구 실측

30 VU 검색 부하(`warmup=2s`, `duration=25s`) 도중 실행 6초 시점에 `docker stop deokhugam-v2-elasticsearch-search-1`으로 검색 ES를 강제 중단하고, k6 종료 후 컨테이너를 재기동해 `waitDurationInOpenState`(10초) 경과 뒤 프로브 요청 5건을 보냈다.

| 항목 | 실측 값 |
| --- | --- |
| 장애 구간 k6 전체 요청 / RPS | 9,612 / 384.48 |
| 상태 코드 (`2xx` / `4xx` / `5xx`) | 9,612 / 0 / 0 (`5xx` 0.00%) |
| 지연 (평균 / p50 / p95 / p99 / 최대) | 80.53ms / 11.77ms / 23.86ms / 2,355.96ms / 8,429.32ms |
| 장애 중 `resilience4j_circuitbreaker_state{name="esSearch"}` | `open=1.0`, `closed=0.0` |
| 실패 호출 / 회로 차단(`not_permitted`) | 36건 / 218건 (OPEN 이후 ES 타임아웃 대기 없이 즉시 Fallback) |
| QueryDSL Fallback 처리 건수 (`fallback=true`) | books 131건, reviews 123건 (총 254건, 전건 200) |
| ES 재기동(8초) + 11초 대기 후 5건 프로브 | `closed=1.0`, `open=0.0` 자동 복구 (`engine="elasticsearch"` 카운터 +5) |
| 복구 후 2차 `bookReindexJob` | 50,000건 `COMPLETED` (14.23s), `deokhugam_books` Alias 원자적 교체 및 구 인덱스 자동 삭제 확인 |

### 통합 테스트 검증

`ElasticsearchSyncReindexIntegrationTest`가 PostgreSQL·Redis·Kafka·ES 8.17.4(Nori) Testcontainers에서 다음을 검증한다.

- `POST /api/admin/batches/{bookReindexJob|reviewReindexJob}/run`: `USER` 403, `ADMIN` 200 `COMPLETED`, 논리 삭제 행 제외 및 Nori 검색 확인
- 2차 재색인 시 새 버전 인덱스로 `_aliases` 원자적 스왑과 구 인덱스 삭제 확인
- 재색인 도중 도서 수정·삭제와 리뷰 비정규화 필드 갱신이 스테이징 인덱스에도 반영돼 스왑 뒤에도 유지되는지 확인
- 도서 생성·수정(리뷰 문서 `bookTitle` 연동 갱신)·논리 삭제 및 리뷰 생성·수정·좋아요 토글·논리 삭제의 Outbox → Kafka → ES 실시간 동기화 확인
- 동일 `eventId` 중복 소비 시 `processed_events` 멱등 스킵 및 `deokhugam_kafka_idempotency_duplicate_total` 증가 확인