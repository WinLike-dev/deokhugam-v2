package com.sprint.deokhugam.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.indices.AnalyzeResponse;
import co.elastic.clients.elasticsearch.indices.analyze.AnalyzeToken;
import com.sprint.deokhugam.book.adapter.search.BookSearchDocument;
import com.sprint.deokhugam.book.application.dto.BookDto;
import com.sprint.deokhugam.book.application.dto.BookSearchCondition;
import com.sprint.deokhugam.book.application.dto.BookSortField;
import com.sprint.deokhugam.book.application.provided.query.BookFinder;
import com.sprint.deokhugam.book.application.required.BookRepositoryPort;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.book.domain.Isbn;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.common.search.SearchIndexDefinitions;
import com.sprint.deokhugam.common.search.SearchIndexManager;
import com.sprint.deokhugam.common.search.SearchProperties;
import com.sprint.deokhugam.review.adapter.search.ReviewSearchDocument;
import com.sprint.deokhugam.review.application.ReviewUseCase;
import com.sprint.deokhugam.review.application.dto.req.ReviewSearchCondition;
import com.sprint.deokhugam.review.application.dto.res.ReviewResponse;
import com.sprint.deokhugam.review.application.required.ReviewLikeRepositoryPort;
import com.sprint.deokhugam.review.application.required.ReviewRepositoryPort;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.review.domain.ReviewLike;
import com.sprint.deokhugam.support.ElasticsearchTestcontainersConfig;
import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import com.sprint.deokhugam.user.application.required.UserRepositoryPort;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.Password;
import com.sprint.deokhugam.user.domain.User;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(
    properties = {
      "app.search.engine=elasticsearch",
      "app.search.books-alias=test_books",
      "app.search.reviews-alias=test_reviews",
      "management.endpoints.web.exposure.include=health,info,prometheus"
    })
@AutoConfigureMockMvc
@AutoConfigureMetrics
@ActiveProfiles("test")
@Import({IntegrationTestcontainersConfig.class, ElasticsearchTestcontainersConfig.class})
@Transactional
class ElasticsearchSearchIntegrationTest {

  private static final String BOOKS_INDEX = "test_books_v1";
  private static final String REVIEWS_INDEX = "test_reviews_v1";
  private static final Instant BASE = Instant.parse("2026-01-01T00:00:00Z");

  @Autowired private ElasticsearchClient client;
  @Autowired private SearchIndexManager indexManager;
  @Autowired private SearchProperties searchProperties;
  @Autowired private BookFinder bookFinder;
  @Autowired private ReviewUseCase reviewUseCase;
  @Autowired private BookRepositoryPort bookRepositoryPort;
  @Autowired private ReviewRepositoryPort reviewRepositoryPort;
  @Autowired private ReviewLikeRepositoryPort reviewLikeRepositoryPort;
  @Autowired private UserRepositoryPort userRepositoryPort;
  @Autowired private CircuitBreaker esSearchCircuitBreaker;
  @Autowired private MeterRegistry meterRegistry;
  @Autowired private MockMvc mockMvc;

  @BeforeEach
  void setUp() throws IOException {
    esSearchCircuitBreaker.reset();
    restoreAliases();
    indexManager.deleteIndex(BOOKS_INDEX);
    indexManager.deleteIndex(REVIEWS_INDEX);
    indexManager.createIndex(BOOKS_INDEX, bookIndexBody());
    indexManager.createIndex(REVIEWS_INDEX, reviewIndexBody());
  }

  @AfterEach
  void tearDown() {
    restoreAliases();
  }

  // alias를 바꾼 테스트가 다음 테스트에 영향을 주지 않게 되돌린다
  private void restoreAliases() {
    ReflectionTestUtils.setField(searchProperties, "booksAlias", "test_books");
    ReflectionTestUtils.setField(searchProperties, "reviewsAlias", "test_reviews");
  }

  private String bookIndexBody() {
    return SearchIndexDefinitions.bookIndexBody("test_books");
  }

  private String reviewIndexBody() {
    return SearchIndexDefinitions.reviewIndexBody("test_reviews");
  }

  private static Instant at(int nanos) {
    return BASE.plusNanos(nanos);
  }

  // 문서 id는 실제 API처럼 UUID여야 한다
  private static String id(String name) {
    return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)).toString();
  }

  private BookSearchDocument bookDocument(
      String id,
      String title,
      String author,
      String description,
      String publisher,
      String isbn,
      String publishedDate,
      Instant createdAt,
      double rating,
      int reviewCount) {
    BookSearchDocument document = new BookSearchDocument();
    document.setId(id);
    document.setTitle(title);
    document.setAuthor(author);
    document.setDescription(description);
    document.setPublisher(publisher);
    document.setIsbn(isbn);
    document.setPublishedDate(publishedDate);
    document.setCreatedAt(createdAt.toString());
    document.setUpdatedAt(createdAt.toString());
    document.setRating(rating);
    document.setReviewCount(reviewCount);
    return document;
  }

  private ReviewSearchDocument reviewDocument(
      String id,
      String bookId,
      String bookTitle,
      String userId,
      String nickname,
      String content,
      int rating,
      Instant createdAt) {
    ReviewSearchDocument document = new ReviewSearchDocument();
    document.setId(id);
    document.setBookId(bookId);
    document.setBookTitle(bookTitle);
    document.setUserId(userId);
    document.setUserNickname(nickname);
    document.setContent(content);
    document.setRating(rating);
    document.setCreatedAt(createdAt.toString());
    document.setUpdatedAt(createdAt.toString());
    return document;
  }

  private void indexBooks(BookSearchDocument... documents) throws IOException {
    for (BookSearchDocument document : documents) {
      client.index(request -> request.index("test_books").id(document.getId()).document(document));
    }
    client.indices().refresh(request -> request.index("test_books"));
  }

  private void indexReviews(ReviewSearchDocument... documents) throws IOException {
    for (ReviewSearchDocument document : documents) {
      client.index(
          request -> request.index("test_reviews").id(document.getId()).document(document));
    }
    client.indices().refresh(request -> request.index("test_reviews"));
  }

  private List<String> analyze(String text) throws IOException {
    AnalyzeResponse response =
        client
            .indices()
            .analyze(request -> request.index("test_books").analyzer("ko_nori").text(text));
    return response.tokens().stream().map(AnalyzeToken::token).toList();
  }

  private CursorPageResponse<BookDto> searchBooks(
      String keyword, BookSortField field, Sort.Direction direction, int limit) {
    return bookFinder.search(new BookSearchCondition(keyword, field, direction, null, null), limit);
  }

  private CursorPageResponse<BookDto> searchBooksNext(
      String keyword,
      BookSortField field,
      Sort.Direction direction,
      String cursor,
      Instant after,
      int limit) {
    return bookFinder.search(
        new BookSearchCondition(keyword, field, direction, cursor, after), limit);
  }

  private List<String> allBookIds(BookSortField field, Sort.Direction direction, int limit) {
    List<String> ids = new ArrayList<>();
    CursorPageResponse<BookDto> page = searchBooks(null, field, direction, limit);
    while (true) {
      page.content().forEach(book -> ids.add(book.id().toString()));
      if (!page.hasNext()) {
        return ids;
      }
      page = searchBooksNext(null, field, direction, page.nextCursor(), page.nextAfter(), limit);
    }
  }

  private CursorPageResponse<ReviewResponse> searchReviews(
      ReviewSearchCondition condition, UUID requestUserId) {
    return reviewUseCase.searchReviewsByPagination(condition, requestUserId);
  }

  private List<String> allReviewIds(String userId, String orderBy, String direction, int limit) {
    ReviewSearchCondition condition =
        new ReviewSearchCondition(
            userId == null ? null : UUID.fromString(userId),
            null,
            null,
            orderBy,
            direction,
            null,
            null,
            limit);
    List<String> ids = new ArrayList<>();
    CursorPageResponse<ReviewResponse> page = searchReviews(condition, null);
    while (true) {
      page.content().forEach(review -> ids.add(review.id().toString()));
      if (!page.hasNext()) {
        return ids;
      }
      page =
          searchReviews(
              new ReviewSearchCondition(
                  condition.userId(),
                  null,
                  null,
                  orderBy,
                  direction,
                  page.nextCursor(),
                  page.nextAfter(),
                  limit),
              null);
    }
  }

  // ===== 1. Nori 분석기 =====

  @Test
  @DisplayName("Nori는 복합명사를 분해하고 조사를 제거한다")
  void noriAnalyzer() throws IOException {
    assertThat(analyze("자바프로그래밍")).contains("자바", "프로그래밍");
    assertThat(analyze("트래픽 병목이")).contains("트래픽", "병목").doesNotContain("이");
    assertThat(analyze("실행 계획을")).contains("실행", "계획").doesNotContain("을");
  }

  // ===== 2. 도서 검색 =====

  @Test
  @DisplayName("띄어쓰기 복합명사·설명·출판사·부분 ISBN으로 도서를 찾는다")
  void bookKeywordSearch() throws IOException {
    indexBooks(
        bookDocument(
            id("b1"),
            "자바 프로그래밍 완성",
            "김자바",
            "자바 기본서",
            "한빛미디어",
            "9791162242742",
            "2020-01-01",
            at(0),
            4.5,
            10),
        bookDocument(
            id("b2"),
            "스프링 부트 실전",
            "이스프링",
            "스프링 서버 개발",
            "한빛미디어",
            "9791162242759",
            "2021-01-01",
            at(1),
            4.0,
            5),
        bookDocument(
            id("b3"),
            "데이터베이스 설계",
            "박디비",
            "성능 튜닝과 인덱스",
            "위키북스",
            "9791162242766",
            "2022-01-01",
            at(2),
            3.5,
            3),
        bookDocument(
            id("b4"),
            "자바 성능 튜닝",
            "최자바",
            "자바 프로그래밍 성능 이야기",
            "한빛미디어",
            "9791162242773",
            "2023-01-01",
            at(3),
            5.0,
            7));

    assertThat(titles(searchBooks("자바 프로그래밍", BookSortField.RELEVANCE, Sort.Direction.DESC, 10)))
        .contains("자바 프로그래밍 완성", "자바 성능 튜닝");
    assertThat(titles(searchBooks("스프링 부트", BookSortField.TITLE, Sort.Direction.ASC, 10)))
        .containsExactly("스프링 부트 실전");
    assertThat(titles(searchBooks("성능 튜닝", BookSortField.TITLE, Sort.Direction.ASC, 10)))
        .containsExactly("데이터베이스 설계", "자바 성능 튜닝");
    assertThat(titles(searchBooks("한빛미디어", BookSortField.TITLE, Sort.Direction.ASC, 10)))
        .containsExactly("스프링 부트 실전", "자바 성능 튜닝", "자바 프로그래밍 완성");
    assertThat(titles(searchBooks("2742", BookSortField.TITLE, Sort.Direction.ASC, 10)))
        .containsExactly("자바 프로그래밍 완성");
  }

  @Test
  @DisplayName("관련도 정렬은 제목 일치 도서를 설명 일치 도서보다 위에 둔다")
  void bookRelevance() throws IOException {
    indexBooks(
        bookDocument(
            id("title"), "자바 프로그래밍 완성", "김자바", "기본서", "출판사", null, "2020-01-01", at(0), 0, 0),
        bookDocument(
            id("description"),
            "자바 성능 튜닝",
            "최자바",
            "자바 프로그래밍 성능 이야기",
            "출판사",
            null,
            "2021-01-01",
            at(1),
            0,
            0));

    List<String> ids =
        searchBooks("자바 프로그래밍", BookSortField.RELEVANCE, Sort.Direction.DESC, 10).content().stream()
            .map(book -> book.id().toString())
            .toList();

    assertThat(ids).containsExactly(id("title"), id("description"));
  }

  @Test
  @DisplayName("모든 정렬 기준에서 search_after 다중 페이지가 중복·누락 없이 이어진다")
  void bookSearchAfterAllSorts() throws IOException {
    indexBooks(
        bookDocument(
            id("p1"), "가", "저자", "설명", "출판사", "1111111111111", "2020-01-01", at(0), 1.0, 1),
        bookDocument(
            id("p2"), "나", "저자", "설명", "출판사", "2222222222222", "2021-01-01", at(1), 2.0, 2),
        bookDocument(
            id("p3"), "나", "저자", "설명", "출판사", "3333333333333", "2021-01-01", at(2), 2.0, 2),
        bookDocument(
            id("p4"), "다", "저자", "설명", "출판사", "4444444444444", "2022-01-01", at(3), 3.0, 3));

    assertThat(allBookIds(BookSortField.TITLE, Sort.Direction.ASC, 1))
        .containsExactly(id("p1"), id("p2"), id("p3"), id("p4"));
    assertThat(allBookIds(BookSortField.TITLE, Sort.Direction.DESC, 1))
        .containsExactly(id("p4"), id("p3"), id("p2"), id("p1"));
    assertThat(allBookIds(BookSortField.PUBLISHED_DATE, Sort.Direction.ASC, 1))
        .containsExactly(id("p1"), id("p2"), id("p3"), id("p4"));
    assertThat(allBookIds(BookSortField.RATING, Sort.Direction.ASC, 1))
        .containsExactly(id("p1"), id("p2"), id("p3"), id("p4"));
    assertThat(allBookIds(BookSortField.REVIEW_COUNT, Sort.Direction.ASC, 1))
        .containsExactly(id("p1"), id("p2"), id("p3"), id("p4"));
    assertThat(allBookIds(BookSortField.RELEVANCE, Sort.Direction.DESC, 1))
        .containsExactly(id("p4"), id("p3"), id("p2"), id("p1"));
  }

  @Test
  @DisplayName("정렬값과 createdAt이 모두 같으면 id로 갈라 중복·누락 없이 넘긴다")
  void bookSearchAfterTieBreakById() throws IOException {
    indexBooks(
        bookDocument(id("t1"), "같음", "저자", "설명", "출판사", null, "2020-01-01", at(0), 3.0, 1),
        bookDocument(id("t2"), "같음", "저자", "설명", "출판사", null, "2020-01-01", at(0), 3.0, 1),
        bookDocument(id("t3"), "같음", "저자", "설명", "출판사", null, "2020-01-01", at(0), 3.0, 1));
    List<String> ascending = List.of(id("t1"), id("t2"), id("t3")).stream().sorted().toList();

    for (BookSortField field : BookSortField.values()) {
      assertThat(allBookIds(field, Sort.Direction.ASC, 1)).as(field.name()).isEqualTo(ascending);
      assertThat(allBookIds(field, Sort.Direction.DESC, 1))
          .as(field.name())
          .isEqualTo(ascending.reversed());
    }
  }

  // ===== 3. 리뷰 검색 =====

  @Test
  @DisplayName("사용자·도서 필터와 조사 변형 키워드로 리뷰를 찾는다")
  void reviewKeywordAndFilters() throws IOException {
    UUID userId = UUID.randomUUID();
    UUID otherUserId = UUID.randomUUID();
    UUID bookId = UUID.randomUUID();
    UUID otherBookId = UUID.randomUUID();
    indexReviews(
        reviewDocument(
            id("r1"),
            bookId.toString(),
            "자바 프로그래밍",
            userId.toString(),
            "작성자",
            "트래픽 병목이 발생했다",
            5,
            at(0)),
        reviewDocument(
            id("r2"),
            bookId.toString(),
            "자바 프로그래밍",
            otherUserId.toString(),
            "다른사용자",
            "실행 계획을 세웠다",
            4,
            at(1)),
        reviewDocument(
            id("r3"),
            otherBookId.toString(),
            "데이터베이스 설계",
            userId.toString(),
            "작성자",
            "자바 프로그래밍 최적화",
            3,
            at(2)));

    CursorPageResponse<ReviewResponse> byUser =
        searchReviews(
            new ReviewSearchCondition(userId, null, null, "createdAt", "DESC", null, null, 10),
            null);
    assertThat(contents(byUser)).containsExactly("자바 프로그래밍 최적화", "트래픽 병목이 발생했다");

    CursorPageResponse<ReviewResponse> byBook =
        searchReviews(
            new ReviewSearchCondition(null, bookId, null, "createdAt", "DESC", null, null, 10),
            null);
    assertThat(contents(byBook)).containsExactly("실행 계획을 세웠다", "트래픽 병목이 발생했다");

    assertThat(
            contents(
                searchReviews(
                    new ReviewSearchCondition(
                        null, null, "트래픽 병목이", "relevance", "DESC", null, null, 10),
                    null)))
        .containsExactly("트래픽 병목이 발생했다");
    assertThat(
            contents(
                searchReviews(
                    new ReviewSearchCondition(
                        null, null, "실행 계획을", "relevance", "DESC", null, null, 10),
                    null)))
        .containsExactly("실행 계획을 세웠다");
  }

  @Test
  @DisplayName("모든 리뷰 정렬 기준에서 search_after 다중 페이지가 중복·누락 없이 이어진다")
  void reviewSearchAfterAllSorts() throws IOException {
    UUID userId = UUID.randomUUID();
    UUID bookId = UUID.randomUUID();
    indexReviews(
        reviewDocument(id("r1"), bookId.toString(), "책", userId.toString(), "작성자", "내용", 1, at(0)),
        reviewDocument(id("r2"), bookId.toString(), "책", userId.toString(), "작성자", "내용", 2, at(1)),
        reviewDocument(id("r3"), bookId.toString(), "책", userId.toString(), "작성자", "내용", 2, at(2)),
        reviewDocument(id("r4"), bookId.toString(), "책", userId.toString(), "작성자", "내용", 3, at(3)));

    assertThat(allReviewIds(userId.toString(), "createdAt", "ASC", 1))
        .containsExactly(id("r1"), id("r2"), id("r3"), id("r4"));
    assertThat(allReviewIds(userId.toString(), "createdAt", "DESC", 1))
        .containsExactly(id("r4"), id("r3"), id("r2"), id("r1"));
    assertThat(allReviewIds(userId.toString(), "rating", "ASC", 1))
        .containsExactly(id("r1"), id("r2"), id("r3"), id("r4"));
    assertThat(allReviewIds(userId.toString(), "rating", "DESC", 1))
        .containsExactly(id("r4"), id("r3"), id("r2"), id("r1"));
    assertThat(allReviewIds(userId.toString(), "relevance", "ASC", 1))
        .containsExactly(id("r1"), id("r2"), id("r3"), id("r4"));
  }

  @Test
  @DisplayName("리뷰도 정렬값과 createdAt이 같으면 id로 갈라 넘긴다")
  void reviewSearchAfterTieBreakById() throws IOException {
    UUID userId = UUID.randomUUID();
    UUID bookId = UUID.randomUUID();
    indexReviews(
        reviewDocument(id("rt1"), bookId.toString(), "책", userId.toString(), "작성자", "내용", 4, at(0)),
        reviewDocument(id("rt2"), bookId.toString(), "책", userId.toString(), "작성자", "내용", 4, at(0)),
        reviewDocument(
            id("rt3"), bookId.toString(), "책", userId.toString(), "작성자", "내용", 4, at(0)));
    List<String> ascending = List.of(id("rt1"), id("rt2"), id("rt3")).stream().sorted().toList();

    for (String orderBy : List.of("createdAt", "rating", "relevance")) {
      assertThat(allReviewIds(userId.toString(), orderBy, "ASC", 1))
          .as(orderBy)
          .isEqualTo(ascending);
      assertThat(allReviewIds(userId.toString(), orderBy, "DESC", 1))
          .as(orderBy)
          .isEqualTo(ascending.reversed());
    }
  }

  @Test
  @DisplayName("로그인 사용자의 likedByMe를 DB 좋아요에서 채운다")
  void reviewLikedByMe() throws IOException {
    User author =
        userRepositoryPort.save(
            User.create("작성자", Email.to("author@example.com"), Password.to("password")));
    User liker =
        userRepositoryPort.save(
            User.create("좋아요", Email.to("liker@example.com"), Password.to("password")));
    Book book =
        bookRepositoryPort.save(
            Book.create("책", "저자", "소개", "출판사", LocalDate.of(2020, 1, 1), null, null));
    Review review = Review.create(5, "트래픽 병목이 발생했다", author, book);
    review.increaseLikeCount();
    reviewRepositoryPort.save(review);
    reviewLikeRepositoryPort.save(ReviewLike.init(review, liker));

    // 영속화된 리뷰의 id·생성 시각으로 문서를 만든다
    ReviewSearchDocument document = ReviewSearchDocument.from(review);
    indexReviews(document);

    CursorPageResponse<ReviewResponse> page =
        searchReviews(
            new ReviewSearchCondition(
                null, book.getId(), null, "createdAt", "DESC", null, null, 10),
            liker.getId());
    assertThat(page.content()).hasSize(1);
    assertThat(page.content().getFirst().likedByMe()).isTrue();

    CursorPageResponse<ReviewResponse> anonymous =
        searchReviews(
            new ReviewSearchCondition(
                null, book.getId(), null, "createdAt", "DESC", null, null, 10),
            null);
    assertThat(anonymous.content().getFirst().likedByMe()).isFalse();
  }

  // ===== 4. Circuit Breaker + QueryDSL Fallback =====

  @Test
  @DisplayName("ES 도서 검색이 실패하면 회로가 열리고 QueryDSL 결과를 5xx 없이 돌려준다")
  void bookFallback() throws Exception {
    bookRepositoryPort.save(
        Book.create(
            "대체 도서", "저자", "소개", "출판사", LocalDate.of(2020, 1, 1), Isbn.of("9788966260959"), null));
    double before = fallbackCount("books");
    ReflectionTestUtils.setField(searchProperties, "booksAlias", "missing_books_alias");

    for (int i = 0; i < 5; i++) {
      mockMvc.perform(get("/api/books")).andExpect(status().isOk());
    }
    mockMvc.perform(get("/api/books")).andExpect(status().isOk());

    assertThat(esSearchCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    assertThat(fallbackCount("books")).isGreaterThan(before);
    assertThat(circuitBreakerStateMeterExists()).isTrue();

    String scrape =
        mockMvc
            .perform(get("/actuator/prometheus"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(scrape)
        .contains("deokhugam_search_query_seconds_count{engine=\"querydsl\",target=\"books\"")
        .contains("deokhugam_search_query_total{engine=\"querydsl\",fallback=\"true\"")
        .containsPattern("resilience4j_circuitbreaker_state\\{[^}]*name=\"esSearch\"");
  }

  @Test
  @DisplayName("ES 커서로 다음 페이지를 받던 중 장애가 나도 QueryDSL이 그 커서로 이어 준다")
  void fallbackContinuesElasticsearchCursor() throws Exception {
    Book first =
        bookRepositoryPort.save(
            Book.create("가 도서", "저자", "소개", "출판사", LocalDate.of(2020, 1, 1), null, null));
    Book second =
        bookRepositoryPort.save(
            Book.create("나 도서", "저자", "소개", "출판사", LocalDate.of(2020, 1, 1), null, null));
    indexBooks(BookSearchDocument.from(first), BookSearchDocument.from(second));

    CursorPageResponse<BookDto> page =
        searchBooks("도서", BookSortField.TITLE, Sort.Direction.ASC, 1);
    assertThat(titles(page)).containsExactly("가 도서");
    assertThat(page.nextCursor()).startsWith("v1|ELASTICSEARCH|");

    ReflectionTestUtils.setField(searchProperties, "booksAlias", "missing_books_alias");
    CursorPageResponse<BookDto> next =
        searchBooksNext(
            "도서", BookSortField.TITLE, Sort.Direction.ASC, page.nextCursor(), page.nextAfter(), 1);

    assertThat(titles(next)).containsExactly("나 도서");
    assertThat(next.hasNext()).isFalse();
  }

  @Test
  @DisplayName("ES 리뷰 검색이 실패해도 QueryDSL로 대체하고 5xx를 내지 않는다")
  void reviewFallback() throws Exception {
    User user =
        userRepositoryPort.save(
            User.create("작성자", Email.to("fallback@example.com"), Password.to("password")));
    Book book =
        bookRepositoryPort.save(
            Book.create("대체 도서", "저자", "소개", "출판사", LocalDate.of(2020, 1, 1), null, null));
    reviewRepositoryPort.save(Review.create(5, "대체 리뷰", user, book));
    double before = fallbackCount("reviews");
    ReflectionTestUtils.setField(searchProperties, "reviewsAlias", "missing_reviews_alias");

    for (int i = 0; i < 5; i++) {
      mockMvc
          .perform(get("/api/reviews").param("bookId", book.getId().toString()))
          .andExpect(status().isOk());
    }
    mockMvc
        .perform(get("/api/reviews").param("bookId", book.getId().toString()))
        .andExpect(status().isOk());

    assertThat(esSearchCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    assertThat(fallbackCount("reviews")).isGreaterThan(before);
  }

  @Test
  @DisplayName("잘못된 orderBy·cursor 400은 회로를 열지 않는다")
  void invalidInputDoesNotOpenCircuit() throws Exception {
    esSearchCircuitBreaker.reset();
    int before =
        (int)
            meterRegistry
                .find("resilience4j.circuitbreaker.calls")
                .tag("name", "esSearch")
                .tag("kind", "failed")
                .counters()
                .stream()
                .mapToDouble(Counter::count)
                .sum();

    for (int i = 0; i < 10; i++) {
      mockMvc
          .perform(get("/api/reviews").param("orderBy", "author"))
          .andExpect(status().isBadRequest());
      mockMvc
          .perform(
              get("/api/reviews")
                  .param("orderBy", "relevance")
                  .param("cursor", "높음")
                  .param("after", "2026-01-01T00:00:00Z"))
          .andExpect(status().isBadRequest());
    }

    assertThat(esSearchCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    int after =
        (int)
            meterRegistry
                .find("resilience4j.circuitbreaker.calls")
                .tag("name", "esSearch")
                .tag("kind", "failed")
                .counters()
                .stream()
                .mapToDouble(Counter::count)
                .sum();
    assertThat(after).isEqualTo(before);
  }

  private List<String> titles(CursorPageResponse<BookDto> page) {
    return page.content().stream().map(BookDto::title).toList();
  }

  private List<String> contents(CursorPageResponse<ReviewResponse> page) {
    return page.content().stream().map(ReviewResponse::content).toList();
  }

  private double fallbackCount(String target) {
    Counter counter =
        meterRegistry
            .find("deokhugam.search.query")
            .tag("engine", "querydsl")
            .tag("target", target)
            .tag("fallback", "true")
            .counter();
    return counter == null ? 0 : counter.count();
  }

  private boolean circuitBreakerStateMeterExists() {
    return !meterRegistry
        .find("resilience4j.circuitbreaker.state")
        .tag("name", "esSearch")
        .gauges()
        .isEmpty();
  }
}
