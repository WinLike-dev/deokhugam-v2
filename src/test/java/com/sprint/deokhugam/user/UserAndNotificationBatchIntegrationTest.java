package com.sprint.deokhugam.user;

import static com.sprint.deokhugam.support.SecurityTestHelper.authAdmin;
import static com.sprint.deokhugam.support.SecurityTestHelper.authUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sprint.deokhugam.book.adapter.persistence.BookJpaRepository;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.comment.adapter.persistence.CommentJpaRepository;
import com.sprint.deokhugam.comment.domain.Comment;
import com.sprint.deokhugam.common.batch.MaintenanceBatchRunner;
import com.sprint.deokhugam.common.cache.CacheRegion;
import com.sprint.deokhugam.common.cache.RedisLookAsideCache;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import com.sprint.deokhugam.notification.adapter.persistence.NotificationJpaRepository;
import com.sprint.deokhugam.notification.domain.Notification;
import com.sprint.deokhugam.review.adapter.persistence.ReviewJpaRepository;
import com.sprint.deokhugam.review.adapter.persistence.ReviewLikeJpaRepository;
import com.sprint.deokhugam.review.domain.Review;
import com.sprint.deokhugam.review.domain.ReviewLike;
import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import com.sprint.deokhugam.user.adapter.persistence.UserJpaRepository;
import com.sprint.deokhugam.user.adapter.persistence.UserRankingStatsConverter;
import com.sprint.deokhugam.user.adapter.persistence.UserSocialAccountJpaRepository;
import com.sprint.deokhugam.user.application.UserDeletionService;
import com.sprint.deokhugam.user.domain.Email;
import com.sprint.deokhugam.user.domain.Password;
import com.sprint.deokhugam.user.domain.SocialProvider;
import com.sprint.deokhugam.user.domain.User;
import com.sprint.deokhugam.user.domain.UserSocialAccount;
import com.sprint.deokhugam.user.domain.ranking.Period.AllTime;
import com.sprint.deokhugam.user.domain.ranking.Period.Daily;
import com.sprint.deokhugam.user.domain.ranking.Period.Monthly;
import com.sprint.deokhugam.user.domain.ranking.Period.Weekly;
import com.sprint.deokhugam.user.domain.ranking.PeriodStats;
import com.sprint.deokhugam.user.domain.ranking.UserActivityMetrics;
import com.sprint.deokhugam.user.domain.ranking.UserRankingStats;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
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
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.step.StepExecution;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.SerializationUtils;
import tools.jackson.databind.json.JsonMapper;

/*
 PR #9의 유지보수 배치(파워 유저 마감, 탈퇴 회원 정리, 만료 알림 정리)를 실제 PostgreSQL·Redis로 검증한다.
 - 청크 크기는 5로 낮춰 중간 청크 실패와 재시작을 재현한다 (app.batch.chunk-size).
 - 실패 주입은 users 갱신 트리거로, 중복 검증은 갱신 감사 테이블로 한다.
*/
@SpringBootTest
@SpringBatchTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
@TestPropertySource(properties = "app.batch.chunk-size=5")
class UserAndNotificationBatchIntegrationTest {

  private static final AtomicLong RUN_IDS = new AtomicLong(System.currentTimeMillis());
  private static final UserActivityMetrics METRICS = new UserActivityMetrics(1, 2, 3, 4);

  @Autowired JobOperatorTestUtils jobs;
  @Autowired Job powerUserCloseJob;
  @Autowired Job accountPurgeJob;
  @Autowired Job notificationCleanupJob;
  @Autowired MockMvc mvc;
  @Autowired JsonMapper mapper;
  @Autowired JdbcTemplate jdbc;
  @Autowired StringRedisTemplate redis;
  @Autowired RedisLookAsideCache cache;
  @Autowired MeterRegistry meters;
  @Autowired UserJpaRepository users;
  @Autowired BookJpaRepository books;
  @Autowired ReviewJpaRepository reviews;
  @Autowired ReviewLikeJpaRepository likes;
  @Autowired CommentJpaRepository comments;
  @Autowired NotificationJpaRepository notifications;
  @Autowired UserSocialAccountJpaRepository socialAccounts;

  @MockitoSpyBean UserDeletionService deletionService;

  private final LocalDate today = LocalDate.now(RankingPeriod.ZONE);

  @BeforeEach
  void setUp() {
    clean();
  }

  @AfterEach
  void tearDown() {
    clean();
  }

  @Test
  void 파워유저_마감은_누락일을_따라잡고_캐시와_메트릭을_남긴다() throws Exception {
    // 3일·1일 마감이 누락된 활성 사용자
    User lagging = saveUser("누락3일", accumulated(today.minusDays(3)));
    User laggingTwo = saveUser("누락3일b", accumulated(today.minusDays(3)));
    User recent = saveUser("누락1일", accumulated(today.minusDays(1)));

    double readBefore = items("powerUserCloseJob", "powerUserCloseStep", "read");
    double writeBefore = items("powerUserCloseJob", "powerUserCloseStep", "write");

    JobExecution run = run(powerUserCloseJob, closeParams(today, RUN_IDS.incrementAndGet()));

    assertThat(run.getStatus()).isEqualTo(BatchStatus.COMPLETED);
    // 누락한 날들을 매일 마감한 것과 같은 통계로 한 번에 따라잡는다
    assertThat(statsOf(lagging)).isEqualTo(accumulated(today.minusDays(3)).close(today));
    assertThat(statsOf(laggingTwo)).isEqualTo(accumulated(today.minusDays(3)).close(today));
    assertThat(statsOf(recent)).isEqualTo(accumulated(today.minusDays(1)).close(today));
    assertThat(publishedOn(lagging)).isEqualTo(today);
    assertThat(publishedOn(recent)).isEqualTo(today);

    assertThat(items("powerUserCloseJob", "powerUserCloseStep", "read") - readBefore).isEqualTo(3);
    assertThat(items("powerUserCloseJob", "powerUserCloseStep", "write") - writeBefore)
        .isEqualTo(3);

    // 마감 뒤 파워 유저 캐시를 워밍한다
    assertThat(redis.hasKey("cache:power-users:" + today + ":DAILY:DESC:20")).isTrue();
    assertThat(redis.hasKey("cache:power-users:" + today + ":ALL_TIME:DESC:20")).isTrue();
  }

  @Test
  void 파워유저_마감은_중간청크_실패후_같은파라미터로_재시작해도_중복이_없다() throws Exception {
    int total = 20;
    List<UUID> ids = insertPowerUsers(total);
    installFailTrigger(ids.subList(5, 10));

    JobParameters parameters = closeParams(today, RUN_IDS.incrementAndGet());
    JobExecution first = run(powerUserCloseJob, parameters);

    // 1번째 청크(5건)는 커밋되고 2번째 청크에서 실패한다
    assertThat(first.getStatus()).isEqualTo(BatchStatus.FAILED);
    StepExecution failed = first.getStepExecutions().iterator().next();
    assertThat(failed.getCommitCount()).isEqualTo(1);
    assertThat(failed.getRollbackCount()).isEqualTo(1);
    assertThat(failed.getReadCount()).isEqualTo(10);
    assertThat(failed.getWriteCount()).isEqualTo(5);
    assertThat(auditCount()).isEqualTo(5);
    // Keyset 체크포인트가 저장돼 재시작 지점을 남긴다
    String context =
        jdbc.queryForObject(
            "select short_context from batch_step_execution_context where step_execution_id = ?",
            String.class,
            failed.getId());
    @SuppressWarnings("unchecked")
    Map<String, Object> checkpoint =
        (Map<String, Object>) SerializationUtils.deserialize(Base64.getDecoder().decode(context));
    assertThat(checkpoint).containsEntry("lastProcessedId", ids.get(4).toString());

    // 예외 원인 제거 후 같은 파라미터로 재시작
    jdbc.update("delete from batch_fail_ids");
    JobExecution restarted = run(powerUserCloseJob, parameters);

    assertThat(restarted.getStatus()).isEqualTo(BatchStatus.COMPLETED);
    assertThat(restarted.getJobInstance().getId()).isEqualTo(first.getJobInstance().getId());
    StepExecution resumed = restarted.getStepExecutions().iterator().next();
    assertThat(resumed.getCommitCount()).isEqualTo(3);
    assertThat(resumed.getRollbackCount()).isZero();
    assertThat(resumed.getReadCount()).isEqualTo(15);
    assertThat(resumed.getWriteCount()).isEqualTo(15);
    // 누적 20건이 정확히 한 번씩만 갱신됐다
    assertThat(auditCount()).isEqualTo(total);
    assertThat(duplicateAuditCount()).isZero();
    assertThat(
            jdbc.queryForObject(
                "select count(*) from users where ranking_published_on = ?", Long.class, today))
        .isEqualTo(total);
  }

  @Test
  void 탈퇴회원_정리는_만료된_전량을_연관데이터와_함께_삭제한다() throws Exception {
    Instant cutoff = Instant.now().minus(Duration.ofDays(7));
    Book book = book("정리 도서");
    User writer = saveUser("공유작성자", accumulated(today));
    Review shared = reviews.save(Review.create(5, "공유 리뷰", writer, book));

    List<UUID> expired = new ArrayList<>();
    for (int i = 0; i < 25; i++) {
      User user = withdrawnUser("만료탈퇴" + i, cutoff.minus(Duration.ofDays(1)));
      expired.add(user.getId());
      relatedData(user, book, shared);
    }
    User keptWithdrawn = withdrawnUser("미경과탈퇴", cutoff.plus(Duration.ofDays(1)));
    relatedData(keptWithdrawn, book, shared);
    User active = saveUser("활성", accumulated(today));
    relatedData(active, book, shared);

    JobExecution run = run(accountPurgeJob, cleanupParams(cutoff, RUN_IDS.incrementAndGet()));

    assertThat(run.getStatus()).isEqualTo(BatchStatus.COMPLETED);
    for (UUID id : expired) {
      assertThat(users.findById(id)).isEmpty();
      assertThat(countByUser("reviews", id)).isZero();
      assertThat(countByUser("review_likes", id)).isZero();
      assertThat(countByUser("comments", id)).isZero();
      assertThat(countByUser("notifications", id)).isZero();
      assertThat(countByUser("user_social_accounts", id)).isZero();
      // Redis 세션도 함께 폐기됐다
      assertThat(redis.hasKey("auth:revoked-before:" + id)).isTrue();
    }
    // 보존 기간이 안 지난 탈퇴자와 활성 사용자는 남는다
    assertThat(users.findById(keptWithdrawn.getId())).isPresent();
    assertThat(users.findById(active.getId())).isPresent();
    assertThat(countByUser("reviews", keptWithdrawn.getId())).isEqualTo(1);
    assertThat(countByUser("notifications", active.getId())).isEqualTo(1);
  }

  @Test
  void 탈퇴회원_삭제중_예외는_삼키지_않고_건너뛴다() throws Exception {
    Instant cutoff = Instant.now().minus(Duration.ofDays(7));
    UUID first = withdrawnUser("삭제대상1", cutoff.minus(Duration.ofDays(1))).getId();
    UUID failing = withdrawnUser("삭제실패", cutoff.minus(Duration.ofDays(1))).getId();
    UUID last = withdrawnUser("삭제대상2", cutoff.minus(Duration.ofDays(1))).getId();
    doThrow(new BusinessException(CommonErrorCode.INTERNAL_ERROR))
        .when(deletionService)
        .hardDelete(failing);

    JobExecution run = run(accountPurgeJob, cleanupParams(cutoff, RUN_IDS.incrementAndGet()));

    assertThat(run.getStatus()).isEqualTo(BatchStatus.COMPLETED);
    StepExecution step = run.getStepExecutions().iterator().next();
    // v1.0처럼 조용히 넘어가지 않고 skip으로 집계한다
    assertThat(step.getSkipCount()).isEqualTo(1);
    assertThat(users.findById(failing)).isPresent();
    assertThat(users.findById(first)).isEmpty();
    assertThat(users.findById(last)).isEmpty();
  }

  @Test
  void 만료된_확인_알림만_청크로_삭제한다() throws Exception {
    Instant cutoff = Instant.now().minus(Duration.ofDays(7));
    User owner = saveUser("알림주인", accumulated(today));
    Book book = book("알림 도서");
    Review review = reviews.save(Review.create(5, "알림 리뷰", owner, book));

    List<UUID> expired = new ArrayList<>();
    for (int i = 0; i < 12; i++) {
      expired.add(insertNotification(owner, review, true, cutoff.minus(Duration.ofDays(3))));
    }
    List<UUID> keptConfirmed = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      keptConfirmed.add(insertNotification(owner, review, true, cutoff.plus(Duration.ofDays(1))));
    }
    List<UUID> unconfirmed = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      unconfirmed.add(insertNotification(owner, review, false, null));
    }

    JobExecution run =
        run(notificationCleanupJob, cleanupParams(cutoff, RUN_IDS.incrementAndGet()));

    assertThat(run.getStatus()).isEqualTo(BatchStatus.COMPLETED);
    for (UUID id : expired) {
      assertThat(notificationExists(id)).isFalse();
    }
    for (UUID id : keptConfirmed) {
      assertThat(notificationExists(id)).isTrue();
    }
    for (UUID id : unconfirmed) {
      assertThat(notificationExists(id)).isTrue();
    }
  }

  @Test
  void 관리자만_유지보수_배치를_수동_실행한다() throws Exception {
    saveUser("관리자배치대상", accumulated(today.minusDays(1)));

    for (String job :
        List.of(
            MaintenanceBatchRunner.POWER_USER_CLOSE_JOB,
            MaintenanceBatchRunner.ACCOUNT_PURGE_JOB,
            MaintenanceBatchRunner.NOTIFICATION_CLEANUP_JOB)) {
      mvc.perform(post("/api/admin/batches/" + job + "/run").with(authUser(UUID.randomUUID())))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.code").value("AUTH_FORBIDDEN"));
    }

    mvc.perform(
            post("/api/admin/batches/" + MaintenanceBatchRunner.POWER_USER_CLOSE_JOB + "/run")
                .param("targetDate", today.toString())
                .param("runId", String.valueOf(RUN_IDS.incrementAndGet()))
                .with(authAdmin(UUID.randomUUID())))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].jobName").value("powerUserCloseJob"))
        .andExpect(jsonPath("$[0].status").value("COMPLETED"))
        .andExpect(jsonPath("$[0].readCount").value(1))
        .andExpect(jsonPath("$[0].writeCount").value(1))
        .andExpect(jsonPath("$[0].executionId").isNumber());

    for (String job :
        List.of(
            MaintenanceBatchRunner.ACCOUNT_PURGE_JOB,
            MaintenanceBatchRunner.NOTIFICATION_CLEANUP_JOB)) {
      mvc.perform(
              post("/api/admin/batches/" + job + "/run")
                  .param("cutoff", Instant.now().minus(Duration.ofDays(7)).toString())
                  .param("runId", String.valueOf(RUN_IDS.incrementAndGet()))
                  .with(authAdmin(UUID.randomUUID())))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.length()").value(1))
          .andExpect(jsonPath("$[0].jobName").value(job))
          .andExpect(jsonPath("$[0].status").value("COMPLETED"))
          .andExpect(jsonPath("$[0].executionId").isNumber());
    }
  }

  // @SpringBatchTest의 JobScope 리스너는 JobExecution을 돌려주는 메서드 중 이 이름을 먼저 쓴다
  public JobExecution getJobExecution() {
    return MetaDataInstanceFactory.createJobExecution();
  }

  private JobExecution run(Job job, JobParameters parameters) throws Exception {
    jobs.setJob(job);
    return jobs.startJob(parameters);
  }

  private JobParameters closeParams(LocalDate targetDate, long runId) {
    return new JobParametersBuilder()
        .addLocalDate("targetDate", targetDate)
        .addLong("runId", runId)
        .toJobParameters();
  }

  private JobParameters cleanupParams(Instant cutoff, long runId) {
    return new JobParametersBuilder()
        .addString("cutoff", cutoff.toString())
        .addLong("runId", runId)
        .toJobParameters();
  }

  private User saveUser(String nickname, UserRankingStats stats) {
    User user =
        User.create(nickname, Email.to(UUID.randomUUID() + "@example.com"), Password.to("encoded"));
    user.updateRankingStats(stats);
    return users.save(user);
  }

  private User withdrawnUser(String nickname, Instant deletedAt) {
    User user =
        User.create(nickname, Email.to(UUID.randomUUID() + "@example.com"), Password.to("encoded"));
    user.initializeRankingStats(today);
    user.softDelete();
    ReflectionTestUtils.setField(user, "deletedAt", deletedAt);
    return users.save(user);
  }

  private void relatedData(User user, Book book, Review shared) {
    reviews.save(Review.create(5, "탈퇴 리뷰", user, book));
    likes.save(ReviewLike.init(shared, user));
    comments.save(Comment.create(shared, user, "탈퇴 댓글"));
    notifications.save(Notification.createComment(user, shared, "내용", "작성자"));
    socialAccounts.save(
        new UserSocialAccount(user, SocialProvider.GOOGLE, "provider-" + user.getId()));
  }

  private Book book(String title) {
    return books.save(Book.create(title, "저자", "소개", "출판사", LocalDate.of(2020, 1, 1), null, null));
  }

  private UserRankingStats accumulated(LocalDate date) {
    UserRankingStats empty = UserRankingStats.empty(date);
    PeriodStats current =
        new PeriodStats(
            new Daily(date, METRICS),
            new Weekly(date, METRICS),
            new Monthly(date, METRICS),
            new AllTime(METRICS));
    return new UserRankingStats(current, empty.published(), null);
  }

  private UserRankingStats statsOf(User user) {
    return users.findById(user.getId()).orElseThrow().getRankingStats();
  }

  private LocalDate publishedOn(User user) {
    return users.findById(user.getId()).orElseThrow().getRankingPublishedOn();
  }

  private List<UUID> insertPowerUsers(int count) {
    UserRankingStats stats = accumulated(today.minusDays(3));
    String json = new UserRankingStatsConverter(mapper).convertToDatabaseColumn(stats);
    List<UUID> ids = new ArrayList<>();
    for (int i = 1; i <= count; i++) {
      UUID id = UUID.fromString(String.format("00000000-0000-0000-0000-%012d", i));
      jdbc.update(
          "insert into users (id, created_at, name, email, password, role, ranking_stats,"
              + " daily_score, weekly_score, monthly_score, all_time_score)"
              + " values (?, now(), ?, ?, 'encoded', 'USER', ?, 0, 0, 0, 0)",
          id,
          "배치" + i,
          "batch-" + i + "@example.com",
          json);
      ids.add(id);
    }
    return ids;
  }

  private void installFailTrigger(List<UUID> failIds) {
    jdbc.execute("create table batch_fail_ids (id uuid primary key)");
    for (UUID id : failIds) {
      jdbc.update("insert into batch_fail_ids (id) values (?)", id);
    }
    jdbc.execute(
        """
        create function power_user_fail_update() returns trigger as $$
        begin
          if exists (select 1 from batch_fail_ids where id = NEW.id) then
            raise exception 'injected batch failure %', NEW.id;
          end if;
          return NEW;
        end $$ language plpgsql
        """);
    jdbc.execute(
        """
        create trigger power_user_fail_update before update on users
        for each row when (NEW.ranking_published_on is distinct from OLD.ranking_published_on)
        execute function power_user_fail_update()
        """);
    jdbc.execute("create table power_user_update_audit (user_id uuid not null)");
    jdbc.execute(
        """
        create function power_user_audit_update() returns trigger as $$
        begin
          insert into power_user_update_audit(user_id) values (NEW.id);
          return NEW;
        end $$ language plpgsql
        """);
    jdbc.execute(
        """
        create trigger power_user_audit_update after update on users
        for each row when (NEW.ranking_published_on is distinct from OLD.ranking_published_on)
        execute function power_user_audit_update()
        """);
  }

  private long auditCount() {
    return jdbc.queryForObject("select count(*) from power_user_update_audit", Long.class);
  }

  private long duplicateAuditCount() {
    return jdbc.queryForObject(
        "select count(*) from (select user_id from power_user_update_audit"
            + " group by user_id having count(*) > 1) duplicated",
        Long.class);
  }

  private UUID insertNotification(
      User user, Review review, boolean confirmed, Instant confirmedAt) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "insert into notifications (id, created_at, user_id, review_id, review_content, type,"
            + " message, confirmed, confirmed_at) values (?, now(), ?, ?, '내용', 'COMMENT',"
            + " '메시지', ?, ?)",
        id,
        user.getId(),
        review.getId(),
        confirmed,
        confirmedAt == null ? null : Timestamp.from(confirmedAt));
    return id;
  }

  private boolean notificationExists(UUID id) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "select exists(select 1 from notifications where id = ?)", Boolean.class, id));
  }

  private long countByUser(String table, UUID userId) {
    return jdbc.queryForObject(
        "select count(*) from " + table + " where user_id = ?", Long.class, userId);
  }

  private double items(String job, String step, String type) {
    Counter counter =
        meters.find("deokhugam.batch.items").tags("job", job, "step", step, "type", type).counter();
    return counter == null ? 0 : counter.count();
  }

  private void clean() {
    for (CacheRegion region : CacheRegion.values()) {
      cache.evictMatching(region, "");
    }
    jdbc.execute("drop trigger if exists power_user_fail_update on users");
    jdbc.execute("drop trigger if exists power_user_audit_update on users");
    jdbc.execute("drop function if exists power_user_fail_update()");
    jdbc.execute("drop function if exists power_user_audit_update()");
    jdbc.execute("drop table if exists power_user_update_audit");
    jdbc.execute("drop table if exists batch_fail_ids");
    jdbc.execute("truncate table users, books, popular_reviews, popular_books cascade");
  }
}
