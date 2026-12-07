package com.sprint.deokhugam.common.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sprint.deokhugam.support.IntegrationTestcontainersConfig;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

// 실제 Redis에서 여러 인스턴스가 같은 잡을 동시에 시작하는 상황을 스레드로 흉내 낸다
@SpringBootTest
@ActiveProfiles("test")
@Import(IntegrationTestcontainersConfig.class)
class BatchScheduleLockTest {

  @Autowired BatchScheduleLock lock;

  @Test
  void 동시에_시작해도_한_곳만_락을_잡고_실행한다() throws Exception {
    String job = "job-" + UUID.randomUUID();
    int instances = 8;
    AtomicInteger executions = new AtomicInteger();
    CountDownLatch ready = new CountDownLatch(instances);
    CountDownLatch start = new CountDownLatch(1);
    CountDownLatch others = new CountDownLatch(instances - 1);
    ExecutorService pool = Executors.newFixedThreadPool(instances);
    try {
      List<Future<Boolean>> results = new ArrayList<>();
      for (int i = 0; i < instances; i++) {
        results.add(
            pool.submit(
                () -> {
                  ready.countDown();
                  start.await();
                  boolean ran =
                      lock.tryRun(
                          job,
                          Duration.ZERO,
                          () -> {
                            executions.incrementAndGet();
                            awaitQuietly(others);
                          });
                  if (!ran) {
                    others.countDown();
                  }
                  return ran;
                }));
      }
      ready.await();
      start.countDown();

      long acquired = 0;
      for (Future<Boolean> result : results) {
        if (result.get(10, TimeUnit.SECONDS)) {
          acquired++;
        }
      }
      assertThat(acquired).isOne();
      assertThat(executions).hasValue(1);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void 최소_유지_시간_안에는_같은_잡을_다시_실행하지_않는다() {
    String job = "job-" + UUID.randomUUID();
    AtomicInteger executions = new AtomicInteger();

    assertThat(lock.tryRun(job, Duration.ofMinutes(1), executions::incrementAndGet)).isTrue();
    assertThat(lock.tryRun(job, Duration.ofMinutes(1), executions::incrementAndGet)).isFalse();
    assertThat(executions).hasValue(1);
  }

  @Test
  void 실패해도_락을_풀어_다음_실행을_막지_않는다() {
    String job = "job-" + UUID.randomUUID();

    assertThatThrownBy(
            () ->
                lock.tryRun(
                    job,
                    Duration.ZERO,
                    () -> {
                      throw new IllegalStateException("배치 실패");
                    }))
        .isInstanceOf(IllegalStateException.class);
    assertThat(lock.tryRun(job, Duration.ZERO, () -> {})).isTrue();
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await(5, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
