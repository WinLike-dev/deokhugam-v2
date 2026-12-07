package com.sprint.deokhugam.common.batch;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.batch.core.listener.ExecutionContextPromotionListener;
import org.springframework.batch.infrastructure.item.ExecutionContext;

// 이번 실행이 쓴 순위 대상 ID를 Step 컨텍스트에 쌓고 Job 컨텍스트로 올려, 정리 Step이 그 밖의 행을 지운다
public final class SnapshotIds {

  private SnapshotIds() {}

  public static void append(ExecutionContext context, String key, Collection<UUID> ids) {
    Set<String> merged = new LinkedHashSet<>(split(context.getString(key, "")));
    ids.forEach(id -> merged.add(id.toString()));
    context.putString(key, String.join(",", merged));
  }

  public static UUID[] read(ExecutionContext context, String key) {
    return split(context.getString(key, "")).stream().map(UUID::fromString).toArray(UUID[]::new);
  }

  public static ExecutionContextPromotionListener promotion(String key) {
    ExecutionContextPromotionListener listener = new ExecutionContextPromotionListener();
    listener.setKeys(new String[] {key});
    return listener;
  }

  private static Set<String> split(String joined) {
    if (joined.isEmpty()) {
      return Set.of();
    }
    return Arrays.stream(joined.split(",")).collect(Collectors.toCollection(LinkedHashSet::new));
  }
}
