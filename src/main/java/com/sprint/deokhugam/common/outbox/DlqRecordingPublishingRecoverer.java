package com.sprint.deokhugam.common.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.ListenerExecutionFailedException;

// 재시도를 다 쓴 레코드를 .DLT로 보내면서 dead_letter_events에 FAILED로 기록하고 메트릭을 올린다
public class DlqRecordingPublishingRecoverer extends DeadLetterPublishingRecoverer {

  static final String DLQ = "deokhugam.kafka.dlq";

  private final DeadLetterEventStore store;
  private final MeterRegistry registry;

  public DlqRecordingPublishingRecoverer(
      KafkaOperations<?, ?> template, DeadLetterEventStore store, MeterRegistry registry) {
    super(
        template,
        (record, exception) ->
            new TopicPartition(EventTopics.dlt(record.topic()), record.partition()));
    setFailIfSendResultIsError(true);
    this.store = store;
    this.registry = registry;
  }

  @Override
  public void accept(ConsumerRecord<?, ?> record, Consumer<?, ?> consumer, Exception exception) {
    String topic = record.topic();
    String group = consumerGroup(record, consumer, exception);
    String source =
        "%s:%s:%d:%d:%d"
            .formatted(topic, group, record.partition(), record.offset(), record.timestamp());
    UUID id = UUID.nameUUIDFromBytes(source.getBytes(StandardCharsets.UTF_8));
    if (store.exists(id)) {
      return;
    }

    super.accept(record, consumer, exception);
    Throwable cause = NestedExceptionUtils.getMostSpecificCause(exception);
    if (store.recordFailed(
        id,
        eventId(record),
        group,
        topic,
        EventTopics.dlt(topic),
        record.key() == null ? null : record.key().toString(),
        EventHeaders.read(record, OutboxPollingRelay.HEADER_EVENT_TYPE),
        record.value() == null ? "" : record.value().toString(),
        cause.getClass().getSimpleName() + ": " + cause.getMessage())) {
      Counter.builder(DLQ).tag("topic", topic).register(registry).increment();
    }
  }

  private static UUID eventId(ConsumerRecord<?, ?> record) {
    try {
      return EventHeaders.eventId(record);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static String consumerGroup(
      ConsumerRecord<?, ?> record, Consumer<?, ?> consumer, Exception exception) {
    if (exception instanceof ListenerExecutionFailedException failed
        && failed.getGroupId() != null) {
      return failed.getGroupId();
    }
    return consumer == null ? record.topic() : consumer.groupMetadata().groupId();
  }
}
