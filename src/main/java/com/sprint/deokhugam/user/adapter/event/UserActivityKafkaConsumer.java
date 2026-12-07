package com.sprint.deokhugam.user.adapter.event;

import com.sprint.deokhugam.common.outbox.ConsumerGroups;
import com.sprint.deokhugam.common.outbox.EventHeaders;
import com.sprint.deokhugam.common.outbox.EventTopics;
import com.sprint.deokhugam.common.outbox.IdempotentEventExecutor;
import com.sprint.deokhugam.user.application.provided.command.UserActivityCommand;
import com.sprint.deokhugam.user.domain.ranking.UserActivityEvent;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

// 사용자 한 명의 점수 변화를 멱등하게 반영한다. 같은 사용자 이벤트는 같은 파티션에서 순서대로 온다
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
    prefix = "app.events",
    name = "delivery-mode",
    havingValue = "outbox-kafka",
    matchIfMissing = true)
public class UserActivityKafkaConsumer {

  private final IdempotentEventExecutor executor;
  private final UserActivityCommand userActivityCommand;
  private final ObjectMapper mapper;

  @KafkaListener(topics = EventTopics.USER_ACTIVITY, groupId = ConsumerGroups.USER_ACTIVITY)
  public void consume(ConsumerRecord<String, String> record) {
    UUID eventId = EventHeaders.eventId(record);
    executor.execute(ConsumerGroups.USER_ACTIVITY, eventId, () -> handle(record.value()));
  }

  private void handle(String value) {
    UserActivityEvent event =
        mapper.treeToValue(mapper.readTree(value).path("payload"), UserActivityEvent.class);
    userActivityCommand.apply(event);
  }
}
