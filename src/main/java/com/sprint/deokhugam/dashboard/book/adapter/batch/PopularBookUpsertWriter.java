package com.sprint.deokhugam.dashboard.book.adapter.batch;

import com.sprint.deokhugam.common.batch.SnapshotIds;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import java.sql.Date;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.batch.core.listener.StepExecutionListener;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.jdbc.core.JdbcTemplate;

// 같은 (period, baseDate, book_id)를 다시 써도 순위·점수만 바뀐다
public class PopularBookUpsertWriter implements ItemWriter<PopularBookRow>, StepExecutionListener {

  static final String WRITTEN_IDS = "popularBook.writtenIds";

  private static final String UPSERT =
      """
      insert into popular_books
          (id, created_at, book_id, period, base_date, review_count, average_rating, score, rank)
      values (?, now(), ?, ?, ?, ?, ?, ?, ?)
      on conflict (period, base_date, book_id) do update
      set review_count = excluded.review_count,
          average_rating = excluded.average_rating,
          score = excluded.score,
          rank = excluded.rank
      """;

  private final JdbcTemplate jdbc;
  private final RankingPeriod period;
  private final LocalDate baseDate;
  private StepExecution stepExecution;

  public PopularBookUpsertWriter(JdbcTemplate jdbc, RankingPeriod period, LocalDate baseDate) {
    this.jdbc = jdbc;
    this.period = period;
    this.baseDate = baseDate;
  }

  @Override
  public void beforeStep(StepExecution stepExecution) {
    this.stepExecution = stepExecution;
  }

  @Override
  public void write(Chunk<? extends PopularBookRow> chunk) {
    jdbc.batchUpdate(
        UPSERT,
        chunk.getItems(),
        chunk.size(),
        (ps, row) -> {
          ps.setObject(1, UUID.randomUUID());
          ps.setObject(2, row.bookId());
          ps.setString(3, period.name());
          ps.setDate(4, Date.valueOf(baseDate));
          ps.setLong(5, row.reviewCount());
          ps.setDouble(6, row.averageRating());
          ps.setDouble(7, row.score());
          ps.setLong(8, row.rank());
        });
    SnapshotIds.append(
        stepExecution.getExecutionContext(),
        WRITTEN_IDS,
        chunk.getItems().stream().map(PopularBookRow::bookId).toList());
  }
}
