package com.sprint.deokhugam.search;

import static com.sprint.deokhugam.support.SecurityTestHelper.authAdmin;
import static com.sprint.deokhugam.support.SecurityTestHelper.authUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.elasticsearch._types.Refresh;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.GetResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import com.sprint.deokhugam.book.adapter.search.BookSearchDocument;
import com.sprint.deokhugam.book.application.BookCreator;
import com.sprint.deokhugam.book.application.BookSearchSyncService;
import com.sprint.deokhugam.book.application.BookUpdater;
import com.sprint.deokhugam.book.application.dto.BookCreateRequest;
import com.sprint.deokhugam.book.application.dto.BookDto;
import com.sprint.deokhugam.book.application.dto.BookSearchCondition;
import com.sprint.deokhugam.book.application.dto.BookSortField;
import com.sprint.deokhugam.book.application.dto.BookUpdateRequest;
import com.sprint.deokhugam.book.application.provided.command.BookRemover;
import com.sprint.deokhugam.book.application.provided.query.BookFinder;
import com.sprint.deokhugam.book.application.required.BookRepositoryPort;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.book.domain.BookEvent;
import com.sprint.deokhugam.common.outbox.ConsumerGroups;
import com.sprint.deokhugam.common.outbox.EventTopics;
import com.sprint.deokhugam.common.outbox.OutboxPollingRelay;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import com.sprint.deokhugam.common.search.SearchIndexManager;
import com.sprint.deokhugam.review.adapter.search.ReviewSearchDocument;
import com.sprint.deokhugam.review.application.ReviewSearchSyncService;
import com.sprint.deokhugam.review.application.ReviewUseCase;
import com.sprint.deokhugam.review.application.dto.req.CreateReviewCommand;
import com.sprint.deokhugam.review.application.dto.req.ReviewSearchCondition;
import com.sprint.deokhugam.review.application.dto.res.ReviewResponse;
import com.sprint.deokhugam.review.application.required.ReviewRepositoryPort;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.review.domain.ReviewEvent;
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
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.apache.kafka.clients.producer.ProducerRecord;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureMetrics
@ActiveProfiles("test")
@Import({IntegrationTestcontainersConfig.class, ElasticsearchTestcontainersConfig.class})
@TestPropertySource(
    properties = {
      "app.events.delivery-mode=outbox-kafka",
      "app.search.engine=elasticsearch",
      "app.search.books-alias=test_sync_books",
      "app.search.reviews-alias=test_sync_reviews",
      "app.outbox.poll-interval=100ms"
    })
class ElasticsearchSyncReindexIntegrationTest {

  private static final String BOOKS_ALIAS = "test_sync_books";
  private static final String REVIEWS_ALIAS = "test_sync_reviews";
  private static final Duration TIMEOUT = Duration.ofSeconds(30);

  @Autowired ElasticsearchClient client;
  @Autowired SearchIndexManager indexManager;
  @Autowired BookCreator bookCreator;
  @Autowired BookUpdater bookUpdater;
  @Autowired BookRemover bookRemover;
  @Autowired BookFinder bookFinder;
  @Autowired BookSearchSyncService bookSearchSyncService;
  @Autowired ReviewSearchSyncService reviewSearchSyncService;
  @Autowired ReviewUseCase reviewUseCase;
  @Autowired BookRepositoryPort bookRepositoryPort;
  @Autowired ReviewRepositoryPort reviewRepositoryPort;
  @Autowired UserRepositoryPort userRepositoryPort;
  @Autowired OutboxPollingRelay relay;
  @Autowired KafkaTemplate<String, String> kafka;
  @Autowired MeterRegistry registry;
  @Autowired CircuitBreaker esSearchCircuitBreaker;
  @Autowired JdbcTemplate jdbc;
  @Autowired MockMvc mvc;

  private User author;
  private User liker;

  @BeforeEach
  void setUp() throws IOException {
    esSearchCircuitBreaker.reset();
    jdbc.execute(
        """
        truncate table users, books, reviews, comments, review_likes, notifications,
                       popular_books, popular_reviews, outbox_events, processed_events,
                       dead_letter_events cascade
        """);
    deleteIndices(BOOKS_ALIAS);
    deleteIndices(REVIEWS_ALIAS);
    author = newUser("작성자");
    liker = newUser("좋아요");
  }

  @AfterEach
  void tearDown() throws IOException {
    deleteIndices(BOOKS_ALIAS);
    deleteIndices(REVIEWS_ALIAS);
  }

  @Test
  @DisplayName("ADMIN만 재색인을 실행하고 활성 도서·리뷰만 Nori로 검색된다")
  void reindexRequiresAdminAndIndexesActiveRows() throws Exception {
    Book first = newBook("자바 프로그래밍 완성", "김자바");
    Book second = newBook("스프링 부트 실전", "이스프링");
    Book deletedBook = newBook("삭제된 도서", "박삭제");
    jdbc.update("update books set deleted_at = now() where id = ?", deletedBook.getId());

    Review firstReview = reviewRepositoryPort.save(Review.create(5, "트래픽 병목이 발생했다", author, first));
    Review secondReview = reviewRepositoryPort.save(Review.create(4, "실행 계획을 세웠다", liker, second));
    Review deletedReview = reviewRepositoryPort.save(Review.create(3, "지워진 리뷰", liker, first));
    jdbc.update("update reviews set deleted_at = now() where id = ?", deletedReview.getId());

    mvc.perform(
            post("/api/admin/batches/{jobName}/run", "bookReindexJob")
                .with(authUser(UUID.randomUUID())))
        .andExpect(status().isForbidden());

    runJob("bookReindexJob", 2);
    runJob("reviewReindexJob", 2);

    assertThat(count(BOOKS_ALIAS)).isEqualTo(2);
    assertThat(count(REVIEWS_ALIAS)).isEqualTo(2);
    assertThat(bookDocument(deletedBook.getId(), document -> true)).isFalse();
    assertThat(reviewDocument(deletedReview.getId(), document -> true)).isFalse();
    assertThat(bookDocument(first.getId(), document -> true)).isTrue();
    assertThat(bookDocument(second.getId(), document -> true)).isTrue();
    assertThat(reviewDocument(secondReview.getId(), document -> true)).isTrue();

    assertThat(searchBookTitles("자바 프로그래밍")).contains("자바 프로그래밍 완성");
    assertThat(searchReviewContents("트래픽 병목이")).contains("트래픽 병목이 발생했다");
  }

  @Test
  @DisplayName("2차 재색인은 새 버전 인덱스로 Alias를 원자적으로 바꾸고 구 인덱스를 지운다")
  void secondReindexSwapsAliasAndRemovesOldIndex() throws Exception {
    newBook("첫 도서", "저자");
    runJob("bookReindexJob", 1);

    Set<String> firstIndices = indexManager.indicesForAlias(BOOKS_ALIAS);
    assertThat(firstIndices).hasSize(1);
    String oldIndex = firstIndices.iterator().next();

    newBook("새로 추가 도서", "저자");
    runJob("bookReindexJob", 2);

    Set<String> currentIndices = indexManager.indicesForAlias(BOOKS_ALIAS);
    assertThat(currentIndices).hasSize(1).doesNotContain(oldIndex);
    assertThat(indexManager.exists(oldIndex)).isFalse();
    assertThat(count(BOOKS_ALIAS)).isEqualTo(2);
    assertThat(searchBookTitles("새로 추가")).contains("새로 추가 도서");
  }

  @Test
  @DisplayName("재색인 도중 실시간 변경은 스테이징 인덱스에도 반영돼 Alias 스왑 뒤에도 남는다")
  void changesDuringReindexSurviveAliasSwap() throws Exception {
    Book book = newBook("재색인 전 제목", "저자");
    Book removed = newBook("삭제될 도서", "저자");
    Review review = reviewRepositoryPort.save(Review.create(5, "재색인 중 리뷰", author, book));
    runJob("bookReindexJob", 2);
    runJob("reviewReindexJob", 1);

    // 배치가 이미 읽고 지나간 뒤 들어온 변경을 흉내 낸다
    String bookStaging = BOOKS_ALIAS + "_vstaging";
    String reviewStaging = REVIEWS_ALIAS + "_vstaging";
    indexManager.createBooksIndexForReindex(bookStaging);
    indexManager.createReviewsIndexForReindex(reviewStaging);
    reviewSearchSyncService.sync(ReviewEvent.updated(review.getId()));
    bookSearchSyncService.sync(BookEvent.created(removed.getId()));

    jdbc.update("update books set title = ? where id = ?", "재색인 중 수정", book.getId());
    bookSearchSyncService.sync(BookEvent.updated(book.getId()));
    jdbc.update("update books set deleted_at = now() where id = ?", removed.getId());
    bookSearchSyncService.sync(BookEvent.softDeleted(removed.getId()));

    indexManager.finalizeReindex(BOOKS_ALIAS, bookStaging);
    indexManager.finalizeReindex(REVIEWS_ALIAS, reviewStaging);

    assertThat(indexManager.indicesForAlias(BOOKS_ALIAS)).containsExactly(bookStaging);
    assertThat(indexManager.indicesForAlias(indexManager.stagingAlias(BOOKS_ALIAS))).isEmpty();
    assertThat(bookDocument(book.getId(), document -> "재색인 중 수정".equals(document.getTitle())))
        .isTrue();
    assertThat(bookDocument(removed.getId(), document -> true)).isFalse();
    assertThat(
            reviewDocument(review.getId(), document -> "재색인 중 수정".equals(document.getBookTitle())))
        .isTrue();
  }

  @Test
  @DisplayName("재색인 중 삭제된 도서는 툼스톤이 먼저 들어가 Bulk create가 되살리지 못한다")
  void deletedDocumentDoesNotResurrectDuringReindex() throws Exception {
    Book book = newBook("재색인 중 삭제", "저자");
    String staging = BOOKS_ALIAS + "_vtombstone";
    indexManager.createBooksIndexForReindex(staging);

    // Reader가 행을 읽은 뒤 삭제 이벤트가 먼저 도착한 상황
    bookSearchSyncService.sync(BookEvent.softDeleted(book.getId()));
    BulkResponse response =
        client.bulk(
            request ->
                request.operations(
                    BulkOperation.of(
                        operation ->
                            operation.create(
                                create ->
                                    create
                                        .index(staging)
                                        .id(book.getId().toString())
                                        .document(BookSearchDocument.from(book))))));
    assertThat(response.errors()).isTrue();
    assertThat(response.items().getFirst().status()).isEqualTo(409);

    indexManager.finalizeReindex(BOOKS_ALIAS, staging);

    assertThat(count(BOOKS_ALIAS)).isZero();
    assertThat(bookDocument(book.getId(), document -> true)).isFalse();
  }

  @Test
  @DisplayName("스왑 뒤에도 라이브 Alias 검색은 툼스톤을 제외한다")
  void liveAliasFiltersTombstones() throws Exception {
    newBook("검색할 도서", "저자");
    runJob("bookReindexJob", 1);
    String liveIndex = indexManager.indicesForAlias(BOOKS_ALIAS).iterator().next();
    String id = UUID.randomUUID().toString();
    client.index(
        request ->
            request
                .index(liveIndex)
                .id(id)
                .document(Map.of("id", id, "deleted", true))
                .refresh(Refresh.True));

    assertThat(count(liveIndex)).isEqualTo(2);
    assertThat(count(BOOKS_ALIAS)).isEqualTo(1);
  }

  @Test
  @DisplayName("비정상 종료로 남은 고아 스테이징 인덱스는 다음 재색인 시작 때 정리된다")
  void cleansUpAbandonedStagingIndexBeforeReindex() throws Exception {
    newBook("고아 정리 도서", "저자");
    String orphan = BOOKS_ALIAS + "_vorphan";
    indexManager.createBooksIndexForReindex(orphan);

    runJob("bookReindexJob", 1);

    assertThat(indexManager.exists(orphan)).isFalse();
    assertThat(indexManager.indicesForAlias(indexManager.stagingAlias(BOOKS_ALIAS))).isEmpty();
    assertThat(count(BOOKS_ALIAS)).isEqualTo(1);
  }

  @Test
  @DisplayName("도서 생성·수정·삭제가 Kafka 소비로 ES에 반영되고 리뷰의 bookTitle도 따라간다")
  void bookLifecycleIsSyncedToElasticsearch() {
    BookDto created =
        bookCreator.create(
            new BookCreateRequest(
                "자바 프로그래밍 완성", "김자바", "자바 기본서", "한빛미디어", LocalDate.of(2020, 1, 1), null),
            null);
    UUID bookId = created.id();
    relayUntilDrained();
    await(() -> bookDocument(bookId, document -> "자바 프로그래밍 완성".equals(document.getTitle())));

    ReviewResponse review =
        reviewUseCase.createReview(
            new CreateReviewCommand(author.getId(), bookId, 5, "트래픽 병목이 발생했다"));
    relayUntilDrained();
    await(
        () ->
            reviewDocument(review.id(), document -> "자바 프로그래밍 완성".equals(document.getBookTitle())));

    bookUpdater.update(
        bookId,
        new BookUpdateRequest("자바 성능 튜닝", "김자바", "자바 성능 이야기", "한빛미디어", LocalDate.of(2020, 1, 1)),
        null);
    relayUntilDrained();
    await(() -> bookDocument(bookId, document -> "자바 성능 튜닝".equals(document.getTitle())));
    await(
        () -> reviewDocument(review.id(), document -> "자바 성능 튜닝".equals(document.getBookTitle())));

    bookRemover.delete(bookId);
    relayUntilDrained();
    await(() -> !bookDocument(bookId, document -> true));
    assertThat(bookDocument(bookId, document -> true)).isFalse();
  }

  @Test
  @DisplayName("리뷰 생성·수정·좋아요·논리 삭제가 Kafka 소비로 ES에 반영된다")
  void reviewLifecycleIsSyncedToElasticsearch() {
    Book book = newBook("리뷰 도서", "저자");
    ReviewResponse created =
        reviewUseCase.createReview(
            new CreateReviewCommand(author.getId(), book.getId(), 5, "트래픽 병목이 발생했다"));
    relayUntilDrained();
    await(
        () ->
            reviewDocument(created.id(), document -> "트래픽 병목이 발생했다".equals(document.getContent())));

    reviewUseCase.updateReview(author.getId(), created.id(), "실행 계획을 세웠다", 4);
    relayUntilDrained();
    await(
        () ->
            reviewDocument(
                created.id(),
                document ->
                    "실행 계획을 세웠다".equals(document.getContent()) && document.getRating() == 4));

    reviewUseCase.toggleLike(created.id(), liker.getId());
    relayUntilDrained();
    await(() -> reviewDocument(created.id(), document -> document.getLikeCount() == 1));

    reviewUseCase.softDeleteReview(created.id(), author.getId());
    relayUntilDrained();
    await(() -> !reviewDocument(created.id(), document -> true));
    assertThat(reviewDocument(created.id(), document -> true)).isFalse();
  }

  @Test
  @DisplayName("같은 eventId를 두 번 소비하면 ES 동기화는 한 번만 하고 중복 카운터가 오른다")
  void duplicateConsumptionIsSkipped() {
    Book book = newBook("멱등 도서", "저자");
    UUID eventId = UUID.randomUUID();
    double before = duplicateCounter(ConsumerGroups.ES_BOOK_SYNC);

    sendBookEvent(eventId, book.getId());
    sendBookEvent(eventId, book.getId());

    await(() -> processedCount(eventId, ConsumerGroups.ES_BOOK_SYNC) == 1);
    await(() -> duplicateCounter(ConsumerGroups.ES_BOOK_SYNC) == before + 1);

    assertThat(processedCount(eventId, ConsumerGroups.ES_BOOK_SYNC)).isEqualTo(1);
    assertThat(duplicateCounter(ConsumerGroups.ES_BOOK_SYNC)).isEqualTo(before + 1);
    await(() -> bookDocument(book.getId(), document -> "멱등 도서".equals(document.getTitle())));
  }

  private void runJob(String jobName, int expectedWrites) throws Exception {
    mvc.perform(
            post("/api/admin/batches/{jobName}/run", jobName).with(authAdmin(UUID.randomUUID())))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].status").value("COMPLETED"))
        .andExpect(jsonPath("$[0].writeCount").value(expectedWrites));
  }

  private User newUser(String nickname) {
    return userRepositoryPort.save(
        User.create(
            nickname,
            Email.to(nickname + "-" + UUID.randomUUID() + "@example.com"),
            Password.to("abcd1234!")));
  }

  private Book newBook(String title, String authorName) {
    return bookRepositoryPort.save(
        Book.create(title, authorName, "소개", "출판사", LocalDate.of(2020, 1, 1), null, null));
  }

  private long count(String alias) {
    try {
      return client.count(request -> request.index(alias)).count();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private boolean bookDocument(UUID bookId, Predicate<BookSearchDocument> predicate) {
    try {
      GetResponse<BookSearchDocument> response =
          client.get(
              request -> request.index(BOOKS_ALIAS).id(bookId.toString()),
              BookSearchDocument.class);
      return response.found() && predicate.test(response.source());
    } catch (ElasticsearchException | IOException e) {
      return false;
    }
  }

  private boolean reviewDocument(UUID reviewId, Predicate<ReviewSearchDocument> predicate) {
    try {
      GetResponse<ReviewSearchDocument> response =
          client.get(
              request -> request.index(REVIEWS_ALIAS).id(reviewId.toString()),
              ReviewSearchDocument.class);
      return response.found() && predicate.test(response.source());
    } catch (ElasticsearchException | IOException e) {
      return false;
    }
  }

  private List<String> searchBookTitles(String keyword) {
    CursorPageResponse<BookDto> page =
        bookFinder.search(
            new BookSearchCondition(
                keyword, BookSortField.RELEVANCE, Sort.Direction.DESC, null, null),
            20);
    return page.content().stream().map(BookDto::title).toList();
  }

  private List<String> searchReviewContents(String keyword) {
    CursorPageResponse<ReviewResponse> page =
        reviewUseCase.searchReviewsByPagination(
            new ReviewSearchCondition(null, null, keyword, "relevance", "DESC", null, null, 20),
            null);
    return page.content().stream().map(ReviewResponse::content).toList();
  }

  private void sendBookEvent(UUID eventId, UUID bookId) {
    String payload =
        """
        {"eventId":"%s","eventType":"BOOK_STATS_UPDATED","aggregateType":"book",
         "aggregateId":"%s","payload":{"eventType":"BOOK_STATS_UPDATED","bookId":"%s"}}
        """
            .formatted(eventId, bookId, bookId);
    ProducerRecord<String, String> record =
        new ProducerRecord<>(EventTopics.BOOK, bookId.toString(), payload);
    record.headers().add("eventId", bytes(eventId.toString()));
    record.headers().add("eventType", bytes("BOOK_STATS_UPDATED"));
    kafka.send(record).join();
  }

  private int processedCount(UUID eventId, String group) {
    Integer count =
        jdbc.queryForObject(
            "select count(*) from processed_events where event_id = ? and consumer_group = ?",
            Integer.class,
            eventId,
            group);
    return count == null ? 0 : count;
  }

  private double duplicateCounter(String group) {
    Counter counter =
        registry.find("deokhugam.kafka.idempotency.duplicate").tag("group", group).counter();
    return counter == null ? 0 : counter.count();
  }

  private void relayUntilDrained() {
    for (int i = 0; i < 200; i++) {
      if (relay.relayBatch() == 0) {
        return;
      }
    }
    throw new AssertionError("아웃박스 릴레이가 비워지지 않음");
  }

  private void await(Supplier<Boolean> condition) {
    Instant deadline = Instant.now().plus(TIMEOUT);
    while (Instant.now().isBefore(deadline)) {
      if (Boolean.TRUE.equals(condition.get())) {
        return;
      }
      try {
        Thread.sleep(50);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
    }
    throw new AssertionError("조건이 제한 시간 안에 만족되지 않음");
  }

  private void deleteIndices(String alias) throws IOException {
    List<String> indices = new ArrayList<>(indexManager.indicesForAlias(alias));
    try {
      indices.addAll(
          client.indices().get(request -> request.index(alias + "*")).indices().keySet());
    } catch (ElasticsearchException e) {
      if (e.status() != 404) {
        throw e;
      }
    }
    for (String index : indices.stream().distinct().toList()) {
      indexManager.deleteIndex(index);
    }
  }

  private static byte[] bytes(String value) {
    return value.getBytes(StandardCharsets.UTF_8);
  }
}
