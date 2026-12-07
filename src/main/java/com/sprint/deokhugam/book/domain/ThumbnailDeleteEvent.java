package com.sprint.deokhugam.book.domain;

// 썸네일 파일 삭제 요청. objectKey가 null이면 지울 파일이 없다
public record ThumbnailDeleteEvent(String objectKey) {}
