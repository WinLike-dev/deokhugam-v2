package com.sprint.deokhugam.common.search;

import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

// app.search.* 검색 엔진·인덱스·서킷 브레이커 설정
@Getter
@Setter
@ConfigurationProperties(prefix = "app.search")
public class SearchProperties {

  private SearchEngine engine = SearchEngine.QUERYDSL;
  private boolean fallbackEnabled = true;
  private String booksAlias = "deokhugam_books";
  private String reviewsAlias = "deokhugam_reviews";
  private CircuitBreakerSettings circuitBreaker = new CircuitBreakerSettings();

  @Getter
  @Setter
  public static class CircuitBreakerSettings {
    private int slidingWindowSize = 10;
    private int minimumNumberOfCalls = 5;
    private float failureRateThreshold = 50;
    private Duration waitDurationInOpenState = Duration.ofSeconds(10);
    private int permittedCallsInHalfOpenState = 3;
    private Duration slowCallDurationThreshold = Duration.ofMillis(1500);
    private float slowCallRateThreshold = 80;
  }
}
