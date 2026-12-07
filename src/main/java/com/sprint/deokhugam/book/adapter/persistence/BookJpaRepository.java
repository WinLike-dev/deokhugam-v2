package com.sprint.deokhugam.book.adapter.persistence;

import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.book.domain.Isbn;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface BookJpaRepository extends JpaRepository<Book, UUID> {

  boolean existsByIsbn(Isbn isbn);

  // deletedAt이 null인 행만 → 논리 삭제 제외
  Optional<Book> findByIdAndDeletedAtIsNull(UUID bookId);

  // 리뷰 집계를 바꾸는 요청끼리 줄 세운다. 논리 삭제된 도서의 리뷰도 수정·삭제할 수 있어 삭제 여부는 보지 않는다
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select b from Book b where b.id = :bookId")
  Optional<Book> findByIdForUpdate(@Param("bookId") UUID bookId);
}
