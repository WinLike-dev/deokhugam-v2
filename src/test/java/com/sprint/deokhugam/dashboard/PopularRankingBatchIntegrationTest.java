package com.sprint.deokhugam.dashboard;

import static com.sprint.deokhugam.support.SecurityTestHelper.authAdmin;
import static com.sprint.deokhugam.support.SecurityTestHelper.authUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sprint.deokhugam.book.adapter.persistence.BookJpaRepository;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.comment.adapter.persistence.CommentJpaRepository;
import com.sprint.deokhugam.comment.domain.Comment;
import com.sprint.deokhugam.common.cache.CacheRegion;
import com.sprint.deokhugam.common.cache.RedisLookAsideCache;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import com.sprint.deokhugam.review.adapter.persistence.ReviewJpaRepository;
import com.sprint.deokhugam.review.adapter.persistence.ReviewLikeJpaRepository;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.review.domain.ReviewLike;
import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import com.sprint.deokhugam.user.adapter.persistence.UserJpaRepository;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.Password;
import com.sprint.deokhugam.user.domain.User;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.test.JobOperatorTestUtils;
import org.springframework.batch.test.MetaDataInstanceFactory;
import org.springframework.batch.test.context.SpringBatchTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@SpringBatchTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "app.events.delivery-mode=in-process")
@Import(IntegrationTestcontainersConfig.class)
class PopularRankingBatchIntegrationTest {

  private static final AtomicLong RUN_IDS = new AtomicLong(System.currentTimeMillis());

  @Autowired JobOperatorTestUtils jobs;
  @Autowired Job popularBookRankingJob;
  @Autowired Job popularReviewRankingJob;
  @Autowired MockMvc mvc;
  @Autowired JsonMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @Autowired TransactionTemplate transaction;
  @Autowired StringRedisTemplate redis;
  @Autowired RedisLookAsideCache cache;
  @Autowired MeterRegistry meters;
  @Autowired UserJpaRepository users;
  @Autowired BookJpaRepository books;
  @Autowired ReviewJpaRepository reviews;
  @Autowired ReviewLikeJpaRepository likes;
  @Autowired CommentJpaRepository comments;

  private final LocalDate today = LocalDate.now(RankingPeriod.ZONE);
  private Book first;
  private Book second;
  private Book third;
  private Book quiet;
  private Review commented;
  private Review liked;
  private Review onceLiked;
  private Review silent;
  private Review deleted;

  /*
   도서 점수 = 리뷰 수 * 0.4 + 평균 평점 * 0.6
   - first: 5, 5, 4점 → 3 * 0.4 + 4.67 * 0.6 = 4.0 (1위)
   - third: 5, 1점 → 2 * 0.4 + 3 * 0.6 = 2.6 (2위)
   - second: 3점 (+ 삭제된 5점 리뷰) → 1 * 0.4 + 3 * 0.6 = 2.2 (3위)
   리뷰 점수 = 좋아요 * 0.3 + 댓글 * 0.7
   - commented: 댓글 3 → 2.1, liked: 좋아요 2 + 댓글 1 → 1.3, onceLiked: 좋아요 1 → 0.3
   - 삭제된 리뷰의 댓글 5개는 세지 않는다
  */
  @BeforeEach
  void setUp() {
    transaction.executeWithoutResult(
        status -> {
          User a = user("a");
          User b = user("b");
          User c = user("c");
          first = book("첫째");
          second = book("둘째");
          third = book("셋째");
          quiet = book("조용한");

          commented = reviews.save(Review.create(5, "첫째 a", a, first));
          reviews.save(Review.create(5, "첫째 b", b, first));
          reviews.save(Review.create(4, "첫째 c", c, first));
          liked = reviews.save(Review.create(3, "둘째 a", a, second));
          silent = reviews.save(Review.create(5, "셋째 a", a, third));
          onceLiked = reviews.save(Review.create(1, "셋째 b", b, third));
          deleted = reviews.save(Review.create(5, "둘째 b 삭제", b, second));

          for (int i = 0; i < 3; i++) {
            comments.save(Comment.create(commented, b, "댓글 " + i));
          }
          likes.save(ReviewLike.init(liked, b));
          likes.save(ReviewLike.init(liked, c));
          comments.save(Comment.create(liked, c, "댓글"));
          likes.save(ReviewLike.init(onceLiked, c));
          for (int i = 0; i < 5; i++) {
            comments.save(Comment.create(deleted, c, "삭제 리뷰 댓글 " + i));
          }
        });
    jdbc.update("update reviews set deleted_at = now() where id = ?", deleted.getId());
  }

  @AfterEach
  void clear() {
    for (CacheRegion region : CacheRegion.values()) {
      cache.evictMatching(region, "");
    }
    jdbc.execute("truncate table users, books, popular_reviews cascade");
  }

  @Test
  void 인기_도서_배치는_상위_순위를_upsert하고_같은_기준일로_다시_돌려도_결과가_같다() throws Exception {
    double completed = jobTimer("popularBookRankingJob");
    double written = items("popularBookRankingJob", "popularBookRankingStep", "write");
    // 이전 실행이 남긴 순위 밖 행은 재실행 때 지워져야 한다
    jdbc.update(
        "insert into popular_books (id, created_at, book_id, period, base_date, review_count,"
            + " average_rating, score, rank) values (?, now(), ?, 'ALL_TIME', ?, 1, 1, 1, 9)",
        UUID.randomUUID(),
        quiet.getId(),
        today);

    JobExecution run = run(popularBookRankingJob, RankingPeriod.ALL_TIME, today);

    assertThat(run.getStatus()).isEqualTo(BatchStatus.COMPLETED);
    List<Map<String, Object>> ranking = popularBooks(RankingPeriod.ALL_TIME, today);
    assertThat(ranking)
        .extracting(r -> r.get("book_id"), r -> r.get("rank"), r -> r.get("review_count"))
        .containsExactly(
            tuple(first.getId(), 1L, 3L),
            tuple(third.getId(), 2L, 2L),
            tuple(second.getId(), 3L, 1L));
    assertThat(ranking)
        .extracting(r -> (Double) r.get("score"))
        .containsExactly(3 * 0.4 + (14 / 3.0) * 0.6, 2 * 0.4 + 3.0 * 0.6, 1 * 0.4 + 3.0 * 0.6);

    JobExecution rerun = run(popularBookRankingJob, RankingPeriod.ALL_TIME, today);

    assertThat(rerun.getStatus()).isEqualTo(BatchStatus.COMPLETED);
    assertThat(popularBooks(RankingPeriod.ALL_TIME, today)).isEqualTo(ranking);
    assertThat(jobTimer("popularBookRankingJob") - completed).isEqualTo(2);
    assertThat(items("popularBookRankingJob", "popularBookRankingStep", "write") - written)
        .isEqualTo(6);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from batch_job_execution where job_execution_id in (?, ?)"
                    + " and status = 'COMPLETED'",
                Long.class,
                run.getId(),
                rerun.getId()))
        .isEqualTo(2);

    String warm = redis.opsForValue().get("cache:popular-books:ALL_TIME:ASC:20");
    assertThat(warm).isNotNull();
    assertThat(mapper.readTree(warm).path("content").size()).isEqualTo(3);
  }

  @Test
  void 기간_밖_리뷰만_있으면_순위를_비운다() throws Exception {
    // 오늘 쓴 리뷰는 오늘 기준 일간(어제 하루) 집계에 들어가지 않는다
    jdbc.update(
        "insert into popular_books (id, created_at, book_id, period, base_date, review_count,"
            + " average_rating, score, rank) values (?, now(), ?, 'DAILY', ?, 1, 1, 1, 1)",
        UUID.randomUUID(),
        quiet.getId(),
        today);

    JobExecution run = run(popularBookRankingJob, RankingPeriod.DAILY, today);

    assertThat(run.getStatus()).isEqualTo(BatchStatus.COMPLETED);
    assertThat(run.getStepExecutions())
        .filteredOn(step -> step.getStepName().equals("popularBookRankingStep"))
        .singleElement()
        .satisfies(step -> assertThat(step.getReadCount()).isZero());
    assertThat(popularBooks(RankingPeriod.DAILY, today)).isEmpty();
    assertThat(popularBooks(RankingPeriod.DAILY, today.plusDays(1))).isEmpty();

    run(popularBookRankingJob, RankingPeriod.DAILY, today.plusDays(1));
    assertThat(popularBooks(RankingPeriod.DAILY, today.plusDays(1))).hasSize(3);
  }

  @Test
  void 인기_리뷰_배치는_새로_상위_10위에_든_리뷰만_알리고_재실행해도_알림이_늘지_않는다() throws Exception {
    double completed = jobTimer("popularReviewRankingJob");
    double read = items("popularReviewRankingJob", "popularReviewRankingStep", "read");
    // 이전 순위의 1위였던 리뷰는 이번에 활동이 없어 빠진다
    jdbc.update(
        "insert into popular_reviews (id, created_at, review_id, period, rank, score, like_count,"
            + " comment_count) values (?, now(), ?, 'ALL_TIME', 1, 9.9, 33, 0)",
        UUID.randomUUID(),
        silent.getId());

    JobExecution run = run(popularReviewRankingJob, RankingPeriod.ALL_TIME, today);

    assertThat(run.getStatus()).isEqualTo(BatchStatus.COMPLETED);
    List<Map<String, Object>> ranking = popularReviews(RankingPeriod.ALL_TIME);
    assertThat(ranking)
        .extracting(
            r -> r.get("review_id"),
            r -> r.get("rank"),
            r -> r.get("score"),
            r -> r.get("like_count"),
            r -> r.get("comment_count"))
        .containsExactly(
            tuple(commented.getId(), 1L, 2.1, 0L, 3L),
            tuple(liked.getId(), 2L, 1.3, 2L, 1L),
            tuple(onceLiked.getId(), 3L, 0.3, 1L, 0L));
    assertThat(rankedNotifications()).isEqualTo(3);

    JobExecution rerun = run(popularReviewRankingJob, RankingPeriod.ALL_TIME, today);

    assertThat(rerun.getStatus()).isEqualTo(BatchStatus.COMPLETED);
    assertThat(popularReviews(RankingPeriod.ALL_TIME)).isEqualTo(ranking);
    assertThat(rankedNotifications()).isEqualTo(3);
    assertThat(jobTimer("popularReviewRankingJob") - completed).isEqualTo(2);
    assertThat(items("popularReviewRankingJob", "popularReviewRankingStep", "read") - read)
        .isEqualTo(6);

    String warm = redis.opsForValue().get("cache:popular-reviews:ALL_TIME:DESC:20");
    assertThat(warm).isNotNull();
    assertThat(mapper.readTree(warm).path("content").size()).isEqualTo(3);
  }

  @Test
  void 관리자만_배치를_수동_실행하고_실행_결과를_받는다() throws Exception {
    String url = "/api/admin/batches/popularBookRankingJob/run";
    long runId = RUN_IDS.incrementAndGet();

    mvc.perform(post(url).param("period", "ALL_TIME").with(authUser(UUID.randomUUID())))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
    assertThat(popularBooks(RankingPeriod.ALL_TIME, today)).isEmpty();

    mvc.perform(
            post(url)
                .param("period", "ALL_TIME")
                .param("baseDate", today.toString())
                .param("runId", String.valueOf(runId))
                .with(authAdmin(UUID.randomUUID())))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].jobName").value("popularBookRankingJob"))
        .andExpect(jsonPath("$[0].period").value("ALL_TIME"))
        .andExpect(jsonPath("$[0].status").value("COMPLETED"))
        .andExpect(jsonPath("$[0].exitCode").value("COMPLETED"))
        .andExpect(jsonPath("$[0].readCount").value(3))
        .andExpect(jsonPath("$[0].writeCount").value(3))
        .andExpect(jsonPath("$[0].skipCount").value(0))
        .andExpect(jsonPath("$[0].executionId").isNumber());
    assertThat(popularBooks(RankingPeriod.ALL_TIME, today)).hasSize(3);

    // 완료된 runId는 다시 실행하지 않는다
    mvc.perform(
            post(url)
                .param("period", "ALL_TIME")
                .param("baseDate", today.toString())
                .param("runId", String.valueOf(runId))
                .with(authAdmin(UUID.randomUUID())))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("COMMON_CONFLICT"));

    mvc.perform(post("/api/admin/batches/userCleanupJob/run").with(authAdmin(UUID.randomUUID())))
        .andExpect(status().isNotFound());

    mvc.perform(
            post("/api/admin/batches/popularReviewRankingJob/run")
                .param("baseDate", today.toString())
                .with(authAdmin(UUID.randomUUID())))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(4))
        .andExpect(jsonPath("$[3].period").value("ALL_TIME"))
        .andExpect(jsonPath("$[3].writeCount").value(3));
  }

  // @SpringBatchTest의 JobScope 리스너는 JobExecution을 돌려주는 메서드 중 이 이름을 먼저 쓴다
  public JobExecution getJobExecution() {
    return MetaDataInstanceFactory.createJobExecution();
  }

  private JobExecution run(Job job, RankingPeriod period, LocalDate baseDate) throws Exception {
    jobs.setJob(job);
    return jobs.startJob(
        new JobParametersBuilder()
            .addString("period", period.name())
            .addLocalDate("baseDate", baseDate)
            .addLong("runId", RUN_IDS.incrementAndGet())
            .toJobParameters());
  }

  private List<Map<String, Object>> popularBooks(RankingPeriod period, LocalDate baseDate) {
    return jdbc.queryForList(
        "select id, book_id, rank, score, review_count, average_rating from popular_books"
            + " where period = ? and base_date = ? order by rank",
        period.name(),
        baseDate);
  }

  private List<Map<String, Object>> popularReviews(RankingPeriod period) {
    return jdbc.queryForList(
        "select review_id, rank, score, like_count, comment_count from popular_reviews"
            + " where period = ? order by rank",
        period.name());
  }

  private long rankedNotifications() {
    return jdbc.queryForObject(
        "select count(*) from notifications where type = 'RANKED'", Long.class);
  }

  private double jobTimer(String job) {
    Timer timer =
        meters.find("deokhugam.batch.job.duration").tags("job", job, "status", "COMPLETED").timer();
    return timer == null ? 0 : timer.count();
  }

  private double items(String job, String step, String type) {
    Counter counter =
        meters.find("deokhugam.batch.items").tags("job", job, "step", step, "type", type).counter();
    return counter == null ? 0 : counter.count();
  }

  private User user(String name) {
    return users.save(
        User.create(
            "독자 " + name, Email.to("batch-" + name + "@example.com"), Password.to("abcd1234!")));
  }

  private Book book(String title) {
    return books.save(Book.create(title, "저자", "소개", "출판사", LocalDate.of(2020, 1, 1), null, null));
  }
}
