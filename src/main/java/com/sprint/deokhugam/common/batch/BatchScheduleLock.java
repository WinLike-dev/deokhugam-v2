package com.sprint.deokhugam.common.batch;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RBucket;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

// 여러 인스턴스 중 한 곳에서만 같은 잡을 실행한다. 락을 못 잡으면 기다리지 않고 건너뛴다
@Slf4j
@Component
@RequiredArgsConstructor
@EnableConfigurationProperties(BatchJobProperties.class)
public class BatchScheduleLock {

  static final String PREFIX = "lock:batch:";

  private final RedissonClient redisson;

  /*
   holdAtLeast가 양수면 끝난 뒤에도 그 시간 동안 완료 표시를 남긴다.
   잡이 일찍 끝나 락이 풀려도, 시계가 조금 늦은 인스턴스가 같은 회차를 다시 돌지 않게 하려는 것이다.
  */
  public boolean tryRun(String jobName, Duration holdAtLeast, Runnable task) {
    RLock lock = redisson.getLock(PREFIX + jobName);
    if (!tryLock(lock)) {
      log.info("다른 인스턴스가 실행 중이라 건너뜀. job={}", jobName);
      return false;
    }
    try {
      RBucket<String> recent =
          redisson.getBucket(PREFIX + jobName + ":recent", StringCodec.INSTANCE);
      if (holdAtLeast.isPositive() && recent.isExists()) {
        log.info("다른 인스턴스가 방금 실행해서 건너뜀. job={}", jobName);
        return false;
      }
      task.run();
      if (holdAtLeast.isPositive()) {
        recent.set("done", holdAtLeast);
      }
      return true;
    } finally {
      try {
        lock.unlock();
      } catch (IllegalMonitorStateException e) {
        log.warn("실행 중 스케줄 락 소유권을 잃었습니다. job={}", jobName);
      }
    }
  }

  private boolean tryLock(RLock lock) {
    try {
      // lease를 -1로 두면 Redisson Watchdog이 실행 중 자동 갱신한다
      return lock.tryLock(0, -1, TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }
}
