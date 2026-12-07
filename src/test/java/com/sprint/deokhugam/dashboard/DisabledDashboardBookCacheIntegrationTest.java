package com.sprint.deokhugam.dashboard;

import static org.assertj.core.api.Assertions.assertThat;

import com.sprint.deokhugam.book.adapter.persistence.BookJpaRepository;
import com.sprint.deokhugam.book.application.provided.query.BookFinder;
import com.sprint.deokhugam.book.domain.Book;
import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(properties = "app.cache.enabled=false")
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
class DisabledDashboardBookCacheIntegrationTest {

  @Autowired BookJpaRepository books;
  @Autowired BookFinder bookFinder;
  @Autowired StringRedisTemplate redis;
  @Autowired MeterRegistry meters;

  @Test
  void 캐시를_끄면_기존_키를_읽거나_덮어쓰지_않는다() {
    Book book =
        books.save(Book.create("도서", "저자", "소개", "출판사", LocalDate.of(2020, 1, 1), null, null));
    String key = "cache:book:detail:" + book.getId();
    try {
      redis.opsForValue().set(key, "invalid json");
      var bypass =
          meters
              .get("deokhugam.cache.requests")
              .tags("cache", "book_detail", "result", "bypass")
              .counter();
      var loads = meters.get("deokhugam.cache.load").tag("cache", "book_detail").timer();

      assertThat(bookFinder.getById(book.getId()).title()).isEqualTo("도서");
      assertThat(bookFinder.getById(book.getId()).title()).isEqualTo("도서");

      assertThat(redis.opsForValue().get(key)).isEqualTo("invalid json");
      assertThat(bypass.count()).isEqualTo(2);
      assertThat(loads.count()).isEqualTo(2);
    } finally {
      redis.delete(key);
      books.delete(book);
    }
  }
}
