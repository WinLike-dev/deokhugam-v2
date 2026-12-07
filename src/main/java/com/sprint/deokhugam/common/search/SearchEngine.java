package com.sprint.deokhugam.common.search;

// 검색 엔진 선택. 메트릭 태그로도 쓰인다
public enum SearchEngine {
  QUERYDSL("querydsl"),
  ELASTICSEARCH("elasticsearch");

  private final String tag;

  SearchEngine(String tag) {
    this.tag = tag;
  }

  public String tag() {
    return tag;
  }
}
