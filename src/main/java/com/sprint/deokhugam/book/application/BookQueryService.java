package com.sprint.deokhugam.book.application;

import com.sprint.deokhugam.book.application.dto.BookDto;
import com.sprint.deokhugam.book.application.dto.BookSearchCondition;
import com.sprint.deokhugam.book.application.provided.query.BookFinder;
import com.sprint.deokhugam.book.application.required.BookRepositoryPort;
import com.sprint.deokhugam.book.application.required.BookSearchPort;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.book.domain.exception.BookErrorCode;
import com.sprint.deokhugam.common.cache.CacheRegion;
import com.sprint.deokhugam.common.cache.CacheTransactions;
import com.sprint.deokhugam.common.cache.RedisLookAsideCache;
import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import com.sprint.deokhugam.common.pagination.CursorPageResponse;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

// DB 조회만 둔다. 외부 조회는 BookInfoService, IsbnRecognitionService가 트랜잭션 없이 한다
@Service
@RequiredArgsConstructor
public class BookQueryService implements BookFinder {

  private static final TypeReference<BookDto> BOOK_DETAIL = new TypeReference<>() {};

  private final BookRepositoryPort bookRepositoryPort;
  private final BookSearchPort bookSearchPort;
  private final RedisLookAsideCache cache;
  private final CacheTransactions cacheTransactions;

  @Override
  @Transactional(readOnly = true)
  public Book findById(UUID bookId) {
    return bookRepositoryPort
        .findActiveById(bookId)
        .orElseThrow(() -> new BusinessException(BookErrorCode.NOT_FOUND, "bookId=" + bookId));
  }

  @Override
  @Transactional
  public Book findByIdForUpdate(UUID bookId) {
    return bookRepositoryPort
        .findByIdForUpdate(bookId)
        .orElseThrow(() -> new BusinessException(BookErrorCode.NOT_FOUND, "bookId=" + bookId));
  }

  @Override
  public BookDto getById(UUID bookId) {
    return cache.get(
        CacheRegion.BOOK_DETAIL,
        bookId.toString(),
        true,
        BOOK_DETAIL,
        () -> cacheTransactions.read(() -> BookDto.from(findById(bookId))));
  }

  @Override
  public CursorPageResponse<BookDto> search(BookSearchCondition condition, int limit) {
    if (limit < 1 || limit > 100) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT, "limit=" + limit);
    }
    return bookSearchPort.searchPage(condition, limit);
  }
}
