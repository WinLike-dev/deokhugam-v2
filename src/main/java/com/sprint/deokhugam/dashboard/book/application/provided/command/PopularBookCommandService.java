package com.sprint.deokhugam.dashboard.book.application.provided.command;

import com.sprint.deokhugam.common.cache.CacheInvalidation;
import com.sprint.deokhugam.common.cache.CacheRegion;
import com.sprint.deokhugam.dashboard.book.application.required.PopularBookRepositoryPort;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@RequiredArgsConstructor
@Service
public class PopularBookCommandService implements PopularBookCommand {
  private final PopularBookRepositoryPort popularBookRepositoryPort;
  private final CacheInvalidation cacheInvalidation;

  @Override
  @Transactional
  public void deletePopularBook(UUID bookId) {
    popularBookRepositoryPort.deleteByBookId(bookId);
    cacheInvalidation.evictAll(CacheRegion.POPULAR_BOOKS);
  }
}
