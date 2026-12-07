package com.sprint.deokhugam.review.adapter.search;

import com.sprint.deokhugam.review.application.dto.res.ReviewResponse;
import com.sprint.deokhugam.review.domain.Review;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

// Elasticsearch 리뷰 문서. 시간 값은 문자열로 직렬화해 JavaTime 모듈 의존성을 없앤다
@Getter
@Setter
@NoArgsConstructor
public class ReviewSearchDocument {

  private String id;
  private String bookId;
  private String bookTitle;
  private String bookThumbnailUrl;
  private String userId;
  private String userNickname;
  private String content;
  private int rating;
  private int likeCount;
  private int commentCount;
  private String createdAt;
  private String updatedAt;

  public static ReviewSearchDocument from(Review review) {
    ReviewSearchDocument document = new ReviewSearchDocument();
    document.id = review.getId().toString();
    document.bookId = review.getBook().getId().toString();
    document.bookTitle = review.getBook().getTitle();
    document.bookThumbnailUrl = review.getBook().getThumbnailUrl();
    document.userId = review.getUser().getId().toString();
    document.userNickname = review.getUser().getNickname();
    document.content = review.getContent();
    document.rating = review.getRating();
    document.likeCount = review.getLikeCount();
    document.commentCount = review.getCommentCount();
    document.createdAt = review.getCreatedAt() == null ? null : review.getCreatedAt().toString();
    document.updatedAt = review.getUpdatedAt() == null ? null : review.getUpdatedAt().toString();
    return document;
  }

  public ReviewResponse toResponse(boolean likedByMe) {
    return new ReviewResponse(
        UUID.fromString(id),
        UUID.fromString(bookId),
        bookTitle,
        bookThumbnailUrl,
        UUID.fromString(userId),
        userNickname,
        content,
        rating,
        likeCount,
        commentCount,
        likedByMe,
        createdAt == null ? null : Instant.parse(createdAt),
        updatedAt == null ? null : Instant.parse(updatedAt));
  }
}
