package com.sprint.deokhugam.common.search;

import com.sprint.deokhugam.common.exception.BusinessException;
import com.sprint.deokhugam.common.exception.CommonErrorCode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

// ES search_after용 커서(v1|엔진|id|정렬값). 기존 정렬값 커서도 그대로 읽는다
public record SearchCursor(SearchEngine engine, UUID id, String value) {

  private static final String PREFIX = "v1|";

  public static String encode(SearchEngine engine, UUID id, Object value) {
    return PREFIX + engine.name() + "|" + id + "|" + (value == null ? "" : value);
  }

  // v1 형식이 아니면 QueryDSL이 내려준 정렬값 커서로 보고 그대로 둔다
  public static SearchCursor decode(String cursor) {
    String[] parts = cursor.split("\\|", 4);
    if (parts.length != 4 || !cursor.startsWith(PREFIX)) {
      return new SearchCursor(null, null, cursor);
    }
    try {
      UUID id = UUID.fromString(parts[2]);
      if (!id.toString().equals(parts[2])) {
        return new SearchCursor(null, null, cursor);
      }
      return new SearchCursor(SearchEngine.valueOf(parts[1]), id, parts[3]);
    } catch (IllegalArgumentException e) {
      return new SearchCursor(null, null, cursor);
    }
  }

  // 커서에 id가 없으면 같은 (정렬값, createdAt) 묶음을 통째로 건너뛰어 QueryDSL 커서와 맞춘다
  public String elasticsearchId(boolean ascending) {
    return id == null ? (ascending ? "\uffff" : "") : id.toString();
  }

  public static long epochNanos(Instant after) {
    try {
      if (after.isBefore(Instant.EPOCH)) {
        throw new ArithmeticException();
      }
      return Math.addExact(
          Math.multiplyExact(after.getEpochSecond(), 1_000_000_000L), after.getNano());
    } catch (ArithmeticException e) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT, "after=" + after, e);
    }
  }

  public static long epochMillis(LocalDate date) {
    try {
      return Math.multiplyExact(date.toEpochDay(), 86_400_000L);
    } catch (ArithmeticException e) {
      throw new BusinessException(CommonErrorCode.INVALID_INPUT, "cursor=" + date, e);
    }
  }

  public static double rating(String value) {
    double rating = Double.parseDouble(value);
    if (!Double.isFinite(rating)) {
      throw new NumberFormatException(value);
    }
    return rating;
  }

  public static float score(String value) {
    float score = Float.parseFloat(value);
    if (!Float.isFinite(score) || score < 0) {
      throw new NumberFormatException(value);
    }
    return score;
  }
}
