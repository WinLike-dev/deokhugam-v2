package com.sprint.deokhugam.common.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sprint.deokhugam.common.exception.BusinessException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SearchCursorTest {

  @Test
  void ES_커서는_엔진_id_정렬값으로_되돌린다() {
    UUID id = UUID.randomUUID();

    SearchCursor cursor =
        SearchCursor.decode(SearchCursor.encode(SearchEngine.ELASTICSEARCH, id, "클린 | 코드"));

    assertThat(cursor.engine()).isEqualTo(SearchEngine.ELASTICSEARCH);
    assertThat(cursor.id()).isEqualTo(id);
    assertThat(cursor.value()).isEqualTo("클린 | 코드");
    assertThat(cursor.elasticsearchId(true)).isEqualTo(id.toString());
  }

  @Test
  void 기존_정렬값_커서와_v1_형식이_아닌_값은_그대로_둔다() {
    assertThat(SearchCursor.decode("B").value()).isEqualTo("B");
    assertThat(SearchCursor.decode("2013-12-24").value()).isEqualTo("2013-12-24");
    assertThat(SearchCursor.decode("3").value()).isEqualTo("3");
    assertThat(SearchCursor.decode("v1|제목").value()).isEqualTo("v1|제목");
    assertThat(SearchCursor.decode("v1|ELASTICSEARCH|not-uuid|A").value())
        .isEqualTo("v1|ELASTICSEARCH|not-uuid|A");

    SearchCursor plain = SearchCursor.decode("B");
    assertThat(plain.id()).isNull();
    assertThat(plain.elasticsearchId(true)).isEqualTo("￿");
    assertThat(plain.elasticsearchId(false)).isEmpty();
  }

  @Test
  void ES_date_nanos_범위를_벗어난_after는_400이다() {
    assertThat(SearchCursor.epochNanos(Instant.parse("2026-01-01T00:00:00.000000001Z")))
        .isEqualTo(1767225600000000001L);
    assertThatThrownBy(() -> SearchCursor.epochNanos(Instant.parse("1969-12-31T23:59:59Z")))
        .isInstanceOf(BusinessException.class);
    assertThatThrownBy(() -> SearchCursor.epochNanos(Instant.parse("2300-01-01T00:00:00Z")))
        .isInstanceOf(BusinessException.class);
  }

  @Test
  void 점수와_평점은_유한한_수만_받는다() {
    assertThat(SearchCursor.score("1.25")).isEqualTo(1.25f);
    assertThatThrownBy(() -> SearchCursor.score("-1")).isInstanceOf(NumberFormatException.class);
    assertThatThrownBy(() -> SearchCursor.score("NaN")).isInstanceOf(NumberFormatException.class);
    assertThatThrownBy(() -> SearchCursor.rating("Infinity"))
        .isInstanceOf(NumberFormatException.class);
  }
}
