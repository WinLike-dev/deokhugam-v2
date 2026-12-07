package com.sprint.deokhugam.common.outbox;

// 소비자 그룹 이름. processed_events의 consumer_group과 DLQ 기록이 같은 값을 쓴다
public final class ConsumerGroups {

  public static final String NOTIFICATION = "deokhugam-notification";
  public static final String USER_ACTIVITY = "deokhugam-user-activity";
  public static final String STORAGE = "deokhugam-storage";
  public static final String POPULAR_BOOK = "deokhugam-popular-book";

  private ConsumerGroups() {}
}
