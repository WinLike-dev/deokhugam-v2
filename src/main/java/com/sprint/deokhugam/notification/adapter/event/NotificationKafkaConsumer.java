package com.sprint.deokhugam.notification.adapter.event;

import com.sprint.deokhugam.common.outbox.ConsumerGroups;
import com.sprint.deokhugam.common.outbox.EventHeaders;
import com.sprint.deokhugam.common.outbox.EventTopics;
import com.sprint.deokhugam.common.outbox.IdempotentEventExecutor;
import com.sprint.deokhugam.common.ranking.RankingPeriod;
import com.sprint.deokhugam.notification.application.NotificationApplicationService;
import com.sprint.deokhugam.notification.domain.NotifyEvent;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

// 좋아요·댓글·순위 알림을 멱등하게 만든다. 대상 리뷰가 이미 지워졌으면 재시도 없이 넘긴다
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
    prefix = "app.events",
    name = "delivery-mode",
    havingValue = "outbox-kafka",
    matchIfMissing = true)
public class NotificationKafkaConsumer {

  private final IdempotentEventExecutor executor;
  private final NotificationApplicationService notificationApplicationService;
  private final ObjectMapper mapper;

  @KafkaListener(topics = EventTopics.NOTIFICATION, groupId = ConsumerGroups.NOTIFICATION)
  public void consume(ConsumerRecord<String, String> record) {
    UUID eventId = EventHeaders.eventId(record);
    String eventType = EventHeaders.eventType(record);
    executor.execute(ConsumerGroups.NOTIFICATION, eventId, () -> handle(eventType, record.value()));
  }

  private void handle(String eventType, String value) {
    JsonNode payload = mapper.readTree(value).path("payload");
    switch (eventType) {
      case NotifyEvent.LIKE ->
          notificationApplicationService.notifyLike(
              uuid(payload, "reviewId"), text(payload, "actorName"));
      case NotifyEvent.COMMENT ->
          notificationApplicationService.notifyComment(
              uuid(payload, "reviewId"), text(payload, "actorName"));
      case NotifyEvent.RANKED ->
          notificationApplicationService.notifyRanked(
              uuid(payload, "reviewId"),
              RankingPeriod.valueOf(text(payload, "period")),
              payload.path("rank").asLong());
      default -> throw new IllegalArgumentException("알 수 없는 알림 이벤트: " + eventType);
    }
  }

  private static UUID uuid(JsonNode node, String field) {
    return UUID.fromString(node.path(field).asString());
  }

  private static String text(JsonNode node, String field) {
    return node.path(field).asString();
  }
}
