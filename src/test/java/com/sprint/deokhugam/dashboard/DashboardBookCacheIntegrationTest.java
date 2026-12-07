package com.sprint.deokhugam.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sprint.deokhugam.book.adapter.persistence.BookJpaRepository;
import com.sprint.deokhugam.book.application.dto.BookUpdateRequest;
import com.sprint.deokhugam.book.application.provided.command.BookRemover;
import com.sprint.deokhugam.book.application.provided.command.BookReviewStatsCommand;
import com.sprint.deokhugam.book.application.provided.command.BookWriterUseCase;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.common.cache.CacheRegion;
import com.sprint.deokhugam.common.cache.RedisLookAsideCache;
import com.sprint.deokhugam.dashboard.book.adapter.persistence.PopularBookJpaRepository;
import com.sprint.deokhugam.dashboard.book.application.PopularBookRankingUseCase;
import com.sprint.deokhugam.dashboard.book.domain.PopularBook;
import com.sprint.deokhugam.dashboard.book.domain.RankingPeriod;
import com.sprint.deokhugam.dashboard.review.adapter.persistence.PopularReviewJpaRepository;
import com.sprint.deokhugam.dashboard.review.application.provided.PopularReviewUseCase;
import com.sprint.deokhugam.dashboard.review.domain.PopularReview;
import com.sprint.deokhugam.dashboard.review.domain.PopularReviewPeriod;
import com.sprint.deokhugam.review.adapter.persistence.ReviewJpaRepository;
import com.sprint.deokhugam.review.adapter.persistence.ReviewLikeJpaRepository;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.review.domain.ReviewLike;
import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import com.sprint.deokhugam.user.adapter.persistence.UserJpaRepository;
import com.sprint.deokhugam.user.adapter.scheduler.UserRankingScheduler;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.Password;
import com.sprint.deokhugam.user.domain.User;
import com.sprint.deokhugam.user.domain.ranking.UserRankingStats;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
class DashboardBookCacheIntegrationTest {

  @Autowired MockMvc mvc;
  @Autowired JsonMapper mapper;
  @Autowired StringRedisTemplate redis;
  @Autowired RedisLookAsideCache cache;
  @Autowired MeterRegistry meters;
  @Autowired JdbcTemplate jdbc;
  @Autowired TransactionTemplate transaction;
  @Autowired BookJpaRepository books;
  @Autowired UserJpaRepository users;
  @Autowired ReviewJpaRepository reviews;
  @Autowired ReviewLikeJpaRepository likes;
  @Autowired PopularBookJpaRepository popularBooks;
  @Autowired PopularReviewJpaRepository popularReviews;
  @Autowired BookWriterUseCase bookWriter;
  @Autowired BookRemover bookRemover;
  @Autowired BookReviewStatsCommand reviewStats;
  @Autowired PopularBookRankingUseCase bookRanking;
  @Autowired PopularReviewUseCase reviewRanking;
  @Autowired UserRankingScheduler userRanking;

  private final LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
  private UUID bookId;

  @BeforeEach
  void setUp() {
    transaction.executeWithoutResult(
        status -> {
          for (int i = 1; i <= 3; i++) {
            User user =
                User.create(
                    "독자 " + i,
                    Email.to("dashboard" + i + "@example.com"),
                    Password.to("abcd1234!"));
            user.updateRankingStats(UserRankingStats.empty(today.minusDays(1)).close(today));
            users.save(user);

            Book book =
                books.save(
                    Book.create(
                        "도서 " + i, "저자", "소개", "출판사", LocalDate.of(2020, 1, 1), null, null));
            Review review = reviews.save(Review.create(5, "리뷰 " + i, user, book));
            likes.save(ReviewLike.init(review, user));
            popularBooks.save(PopularBook.create(book, RankingPeriod.ALL_TIME, today, 1, 5, i));
            popularReviews.save(
                PopularReview.create(review.getId(), PopularReviewPeriod.ALL_TIME, i, 1, 0));
            if (i == 1) {
              bookId = book.getId();
              popularBooks.save(
                  PopularBook.create(book, RankingPeriod.ALL_TIME, today.minusDays(1), 1, 5, 1));
            }
          }
        });
  }

  @AfterEach
  void clearFixture() {
    for (CacheRegion region : CacheRegion.values()) {
      cache.evictMatching(region, "");
    }
    jdbc.execute("truncate table users, books, popular_reviews cascade");
  }

  @ParameterizedTest
  @CsvSource({
    "books/popular,ASC,popular_books",
    "reviews/popular,DESC,popular_reviews",
    "users/power,DESC,power_users"
  })
  void 첫_페이지는_캐시하고_커서로_넘기면_전체_건수를_유지하며_캐시를_우회한다(String endpoint, String direction, String region)
      throws Exception {
    double hits = counter(region, "hit");
    double bypasses = counter(region, "bypass");
    long loads = loads(region);

    JsonNode first = response(page(endpoint, direction, 1));
    assertThat(first.path("content").size()).isOne();
    assertThat(first.path("totalElements").asLong()).isEqualTo(3);
    assertThat(first.path("hasNext").asBoolean()).isTrue();
    assertThat(response(page(endpoint, direction, 1))).isEqualTo(first);
    assertThat(counter(region, "hit") - hits).isEqualTo(1);
    assertThat(loads(region) - loads).isEqualTo(1);

    MockHttpServletRequestBuilder next =
        page(endpoint, direction, 1)
            .param("cursor", first.path("nextCursor").asString())
            .param("after", first.path("nextAfter").asString());
    JsonNode second = response(next);
    assertThat(second.path("content").size()).isOne();
    assertThat(second.path("content")).isNotEqualTo(first.path("content"));
    assertThat(second.path("totalElements").asLong()).isEqualTo(3);
    assertThat(response(next)).isEqualTo(second);
    assertThat(counter(region, "bypass") - bypasses).isEqualTo(2);
    assertThat(loads(region) - loads).isEqualTo(3);
  }

  @Test
  void 도서_상세_적중과_수정_및_리뷰_통계_커밋_후_무효화() throws Exception {
    var detail = get("/api/books/{id}", bookId);
    String key = "cache:book:detail:" + bookId;
    double hits = counter("book_detail", "hit");
    JsonNode initial = response(detail);
    assertThat(response(detail)).isEqualTo(initial);
    assertThat(counter("book_detail", "hit") - hits).isEqualTo(1);
    String initialCache = redis.opsForValue().get(key);
    assertThat(initialCache).isNotNull();

    transaction.executeWithoutResult(
        status -> {
          bookWriter.update(
              bookId, new BookUpdateRequest("롤백될 제목", "저자", "소개", "출판사", today), null);
          assertThat(redis.opsForValue().get(key)).isEqualTo(initialCache);
          status.setRollbackOnly();
        });
    assertThat(redis.opsForValue().get(key)).isEqualTo(initialCache);
    assertThat(response(detail)).isEqualTo(initial);

    transaction.executeWithoutResult(
        status -> {
          bookWriter.update(bookId, new BookUpdateRequest("바뀐 제목", "저자", "소개", "출판사", today), null);
          assertThat(redis.opsForValue().get(key)).isEqualTo(initialCache);
        });
    assertThat(redis.hasKey(key)).isFalse();
    assertThat(response(detail).path("title").asString()).isEqualTo("바뀐 제목");

    transaction.executeWithoutResult(
        status -> {
          reviewStats.addReview(books.findById(bookId).orElseThrow(), 5);
          assertThat(redis.hasKey(key)).isTrue();
        });
    assertThat(redis.hasKey(key)).isFalse();
    JsonNode after = response(detail);
    assertThat(after.path("reviewCount").asInt()).isEqualTo(1);
    assertThat(after.path("rating").asDouble()).isEqualTo(5);
  }

  @Test
  void 도서_논리_삭제와_영구_삭제는_상세_캐시를_제거한다() throws Exception {
    var detail = get("/api/books/{id}", bookId);
    String key = "cache:book:detail:" + bookId;
    String ranking = "cache:popular-books:ALL_TIME:ASC:20";

    response(detail);
    response(page("books/popular", "ASC", 20));
    assertThat(redis.hasKey(ranking)).isTrue();
    bookRemover.delete(bookId);
    assertThat(redis.hasKey(ranking)).isFalse();
    assertNotCached(detail, key);

    Book other =
        books.save(
            Book.create("영구 삭제 대상", "저자", "소개", "출판사", LocalDate.of(2020, 1, 1), null, null));
    var otherDetail = get("/api/books/{id}", other.getId());
    response(otherDetail);
    bookRemover.hardDelete(other.getId());
    assertNotCached(otherDetail, "cache:book:detail:" + other.getId());
  }

  @Test
  void 배치_커밋_후_이전_변형을_지우고_기본_페이지를_채운다() {
    String bookKey = "cache:popular-books:ALL_TIME:ASC:20";
    String reviewKey = "cache:popular-reviews:ALL_TIME:DESC:20";
    String userPrefix = "cache:power-users:" + today + ":";
    redis.opsForValue().set(bookKey, "old");
    redis.opsForValue().set(reviewKey, "old");
    redis.opsForValue().set(userPrefix + "ALL_TIME:DESC:20", "old");

    String bookVariant = "cache:popular-books:ALL_TIME:DESC:1";
    String reviewVariant = "cache:popular-reviews:ALL_TIME:ASC:1";
    String userVariant = userPrefix + "ALL_TIME:ASC:1";
    redis.opsForValue().set(bookVariant, "old");
    redis.opsForValue().set(reviewVariant, "old");
    redis.opsForValue().set(userVariant, "old");

    transaction.executeWithoutResult(
        status -> {
          bookRanking.calculateRankings(RankingPeriod.ALL_TIME, today.plusDays(1));
          reviewRanking.aggregatePopularReviews(PopularReviewPeriod.ALL_TIME, today.plusDays(1));
          assertThat(redis.opsForValue().get(bookKey)).isEqualTo("old");
          assertThat(redis.opsForValue().get(reviewKey)).isEqualTo("old");
        });
    userRanking.closeRanking();

    assertThat(redis.countExistingKeys(java.util.List.of(bookVariant, reviewVariant, userVariant)))
        .isZero();
    assertWarm(bookKey);
    assertWarm(reviewKey);
    for (var period : com.sprint.deokhugam.user.domain.ranking.RankingPeriod.values()) {
      assertWarm(userPrefix + period + ":DESC:20");
    }
  }

  private void assertWarm(String key) {
    assertThat(redis.opsForValue().get(key)).isNotNull().isNotEqualTo("old");
    assertThat(mapper.readTree(redis.opsForValue().get(key)).path("content").size()).isEqualTo(3);
  }

  private void assertNotCached(MockHttpServletRequestBuilder detail, String key) throws Exception {
    assertThat(redis.hasKey(key)).isFalse();
    mvc.perform(detail).andExpect(status().isNotFound());
    assertThat(redis.hasKey(key)).isFalse();
  }

  private static MockHttpServletRequestBuilder page(String endpoint, String direction, int limit) {
    return get("/api/" + endpoint)
        .param("limit", Integer.toString(limit))
        .param("period", "ALL_TIME")
        .param("direction", direction);
  }

  private JsonNode response(MockHttpServletRequestBuilder request) throws Exception {
    return mapper.readTree(
        mvc.perform(request)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray());
  }

  private double counter(String cacheName, String result) {
    return meters
        .get("deokhugam.cache.requests")
        .tags("cache", cacheName, "result", result)
        .counter()
        .count();
  }

  private long loads(String cacheName) {
    return meters.get("deokhugam.cache.load").tag("cache", cacheName).timer().count();
  }
}
