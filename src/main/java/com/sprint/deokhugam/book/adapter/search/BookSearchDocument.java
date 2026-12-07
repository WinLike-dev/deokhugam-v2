package com.sprint.deokhugam.book.adapter.search;

import com.sprint.deokhugam.book.application.dto.BookDto;
import com.sprint.deokhugam.book.domain.Book;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

// Elasticsearch 도서 문서. 시간 값은 Jackson JavaTime 설정에 기대지 않도록 문자열로 둔다
@Getter
@Setter
@NoArgsConstructor
public class BookSearchDocument {

  private String id;
  private String title;
  private String author;
  private String description;
  private String publisher;
  private String isbn;
  private String publishedDate;
  private String thumbnailUrl;
  private int reviewCount;
  private double rating;
  private String createdAt;
  private String updatedAt;

  public static BookSearchDocument from(Book book) {
    BookSearchDocument document = new BookSearchDocument();
    document.id = book.getId().toString();
    document.title = book.getTitle();
    document.author = book.getAuthor();
    document.description = book.getDescription();
    document.publisher = book.getPublisher();
    document.isbn = book.getIsbn() == null ? null : book.getIsbn().value();
    document.publishedDate =
        book.getPublishedDate() == null ? null : book.getPublishedDate().toString();
    document.thumbnailUrl = book.getThumbnailUrl();
    document.reviewCount = book.getReviewCount();
    document.rating = book.getRating();
    document.createdAt = book.getCreatedAt() == null ? null : book.getCreatedAt().toString();
    document.updatedAt = book.getUpdatedAt() == null ? null : book.getUpdatedAt().toString();
    return document;
  }

  public BookDto toDto() {
    return new BookDto(
        UUID.fromString(id),
        title,
        author,
        description,
        publisher,
        publishedDate == null ? null : LocalDate.parse(publishedDate),
        isbn,
        thumbnailUrl,
        reviewCount,
        rating,
        createdAt == null ? null : Instant.parse(createdAt),
        updatedAt == null ? null : Instant.parse(updatedAt));
  }
}
