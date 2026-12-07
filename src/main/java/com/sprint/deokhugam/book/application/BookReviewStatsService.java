package com.sprint.deokhugam.book.application;

import com.sprint.deokhugam.book.application.provided.command.BookReviewStatsCommand;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.common.cache.CacheInvalidation;
import com.sprint.deokhugam.common.cache.CacheRegion;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 리뷰 도메인이 부르는 쪽이라 리뷰 트랜잭션에 같이 묶인다 (실패하면 리뷰 변경도 함께 롤백)
@Service
@Transactional
@RequiredArgsConstructor
public class BookReviewStatsService implements BookReviewStatsCommand {

  private final CacheInvalidation cacheInvalidation;

  @Override
  public void addReview(Book book, int rating) {
    book.addReview(rating);
    cacheInvalidation.evict(CacheRegion.BOOK_DETAIL, book.getId().toString());
  }

  @Override
  public void removeReview(Book book, int rating) {
    book.removeReview(rating);
    cacheInvalidation.evict(CacheRegion.BOOK_DETAIL, book.getId().toString());
  }

  @Override
  public void changeReviewRating(Book book, int oldRating, int newRating) {
    book.changeReviewScore(oldRating, newRating);
    cacheInvalidation.evict(CacheRegion.BOOK_DETAIL, book.getId().toString());
  }
}
