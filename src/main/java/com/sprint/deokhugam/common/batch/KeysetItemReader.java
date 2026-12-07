package com.sprint.deokhugam.common.batch;

import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStreamReader;

public class KeysetItemReader<T> implements ItemStreamReader<T> {

  private static final String LAST_PROCESSED_ID = "lastProcessedId";

  private final Function<UUID, List<T>> fetchPage;
  private final Function<T, UUID> idOf;
  private Iterator<T> page;
  private UUID lastReadId;
  private UUID lastProcessedId;

  public KeysetItemReader(Function<UUID, List<T>> fetchPage, Function<T, UUID> idOf) {
    this.fetchPage = fetchPage;
    this.idOf = idOf;
  }

  @Override
  public void open(ExecutionContext context) {
    String saved = context.getString(LAST_PROCESSED_ID, null);
    lastProcessedId = saved == null ? null : UUID.fromString(saved);
    lastReadId = lastProcessedId;
    page = Collections.emptyIterator();
  }

  @Override
  public T read() {
    if (!page.hasNext()) {
      page = fetchPage.apply(lastReadId).iterator();
      if (!page.hasNext()) {
        return null;
      }
    }
    T item = page.next();
    lastReadId = idOf.apply(item);
    return item;
  }

  // Writer가 한 건씩 다시 시도할 때도 커서는 이번 트랜잭션에서 쓴 ID까지만 이동한다
  public void writtenThrough(UUID id) {
    lastProcessedId = id;
  }

  @Override
  public void update(ExecutionContext context) {
    if (lastProcessedId != null) {
      context.putString(LAST_PROCESSED_ID, lastProcessedId.toString());
    }
  }

  @Override
  public void close() {
    page = Collections.emptyIterator();
  }
}
