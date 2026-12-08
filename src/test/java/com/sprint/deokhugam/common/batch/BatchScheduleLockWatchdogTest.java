package com.sprint.deokhugam.common.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

class BatchScheduleLockWatchdogTest {

  @Test
  void watchdog가_락을_자동_갱신하도록_lease를_무제한으로_잡는다() throws Exception {
    RedissonClient redisson = mock(RedissonClient.class);
    RLock lock = mock(RLock.class);
    when(redisson.getLock("lock:batch:job")).thenReturn(lock);
    when(lock.tryLock(0, -1, TimeUnit.MILLISECONDS)).thenReturn(true);
    BatchScheduleLock scheduleLock = new BatchScheduleLock(redisson);

    assertThat(scheduleLock.tryRun("job", Duration.ZERO, () -> {})).isTrue();

    verify(lock).tryLock(0, -1, TimeUnit.MILLISECONDS);
    verify(lock).unlock();
  }

  @Test
  void 락_소유권을_잃어도_실행_오류가_그대로_전파된다() throws Exception {
    RedissonClient redisson = mock(RedissonClient.class);
    RLock lock = mock(RLock.class);
    when(redisson.getLock("lock:batch:job")).thenReturn(lock);
    when(lock.tryLock(0, -1, TimeUnit.MILLISECONDS)).thenReturn(true);
    doThrow(new IllegalMonitorStateException()).when(lock).unlock();
    RuntimeException failure = new IllegalStateException("배치 실패");

    assertThatThrownBy(
            () ->
                new BatchScheduleLock(redisson)
                    .tryRun(
                        "job",
                        Duration.ZERO,
                        () -> {
                          throw failure;
                        }))
        .isSameAs(failure);
  }
}
