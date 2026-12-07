package com.sprint.deokhugam.dashboard.review.adapter.batch;

import com.sprint.deokhugam.common.batch.SnapshotIds;
import com.sprint.deokhugam.common.outbox.DomainEventPublisher;
import com.sprint.deokhugam.common.outbox.EventTopics;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import com.sprint.deokhugam.notification.domain.NotifyEvent;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.batch.core.listener.StepExecutionListener;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.jdbc.core.JdbcTemplate;

// popular_reviews에는 유니크 키가 없어 같은 리뷰 행을 지우고 다시 넣는다. 재실행해도 결과가 같다
public class PopularReviewSnapshotWriter
    implements ItemWriter<PopularReviewRow>, StepExecutionListener {

  static final String WRITTEN_IDS = "popularReview.writtenIds";
  static final int NOTIFICATION_LIMIT = 10;

  private static final String INSERT =
      """
      insert into popular_reviews
          (id, created_at, review_id, period, rank, score, like_count, comment_count)
      values (?, now(), ?, ?, ?, ?, ?, ?)
      """;

  private final JdbcTemplate jdbc;
  private final DomainEventPublisher publisher;
  private final RankingPeriod period;
  private StepExecution stepExecution;
  private Set<UUID> previousTop;

  public PopularReviewSnapshotWriter(
      JdbcTemplate jdbc, DomainEventPublisher publisher, RankingPeriod period) {
    this.jdbc = jdbc;
    this.publisher = publisher;
    this.period = period;
  }

  @Override
  public void beforeStep(StepExecution stepExecution) {
    this.stepExecution = stepExecution;
  }

  @Override
  public void write(Chunk<? extends PopularReviewRow> chunk) {
    if (previousTop == null) {
      previousTop = Set.copyOf(findCurrentTop());
    }
    List<? extends PopularReviewRow> rows = chunk.getItems();
    UUID[] reviewIds = rows.stream().map(PopularReviewRow::reviewId).toArray(UUID[]::new);

    jdbc.update(
        "delete from popular_reviews where period = ? and review_id = any(?)",
        ps -> {
          ps.setString(1, period.name());
          ps.setArray(2, ps.getConnection().createArrayOf("uuid", reviewIds));
        });
    jdbc.batchUpdate(
        INSERT,
        rows,
        rows.size(),
        (ps, row) -> {
          ps.setObject(1, UUID.randomUUID());
          ps.setObject(2, row.reviewId());
          ps.setString(3, period.name());
          ps.setLong(4, row.rank());
          ps.setDouble(5, row.score());
          ps.setLong(6, row.likeCount());
          ps.setLong(7, row.commentCount());
        });

    // 이전 상위 10위에 없던 리뷰만 알린다
    for (PopularReviewRow row : rows) {
      if (row.rank() <= NOTIFICATION_LIMIT && !previousTop.contains(row.reviewId())) {
        NotifyEvent event = NotifyEvent.ranked(row.reviewId(), period, row.rank());
        String id = row.reviewId().toString();
        publisher.publish(EventTopics.NOTIFICATION, id, event.eventType(), "review", id, event);
      }
    }
    SnapshotIds.append(stepExecution.getExecutionContext(), WRITTEN_IDS, List.of(reviewIds));
  }

  private List<UUID> findCurrentTop() {
    return jdbc.queryForList(
        "select review_id from popular_reviews where period = ? and rank between 1 and ?",
        UUID.class,
        period.name(),
        NOTIFICATION_LIMIT);
  }
}
