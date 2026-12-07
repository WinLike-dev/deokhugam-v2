package com.sprint.deokhugam.common.outbox;

public final class EventTopics {

  public static final String BOOK = "deokhugam.book.events";
  public static final String REVIEW = "deokhugam.review.events";
  public static final String NOTIFICATION = "deokhugam.notification.events";
  public static final String USER_ACTIVITY = "deokhugam.user-activity.events";
  public static final String STORAGE = "deokhugam.storage.events";

  // 재시도를 다 쓴 레코드는 원본 토픽 이름 뒤에 .DLT를 붙인 토픽으로 보낸다
  public static String dlt(String topic) {
    return topic + ".DLT";
  }

  private EventTopics() {}
}
