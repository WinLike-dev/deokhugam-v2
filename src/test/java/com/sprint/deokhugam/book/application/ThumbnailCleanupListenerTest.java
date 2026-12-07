package com.sprint.deokhugam.book.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.sprint.deokhugam.book.FakeThumbnailStoragePort;
import com.sprint.deokhugam.book.domain.ThumbnailDeleteEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ThumbnailCleanupListenerTest {

  private final FakeThumbnailStoragePort thumbnailStoragePort = new FakeThumbnailStoragePort();
  private final ThumbnailCleanupListener listener =
      new ThumbnailCleanupListener(thumbnailStoragePort);

  @Test
  @DisplayName("삭제 요청이 오면 그 키의 파일을 지운다")
  void deletesObjectKey() {
    listener.handle(new ThumbnailDeleteEvent("books/old.png"));

    assertThat(thumbnailStoragePort.deletedKeys()).containsExactly("books/old.png");
  }

  @Test
  @DisplayName("키가 null이면 지울 파일이 없다")
  void skipsNullKey() {
    listener.handle(new ThumbnailDeleteEvent(null));

    assertThat(thumbnailStoragePort.deletedKeys()).isEmpty();
  }
}
