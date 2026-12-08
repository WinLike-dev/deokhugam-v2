package com.sprint.deokhugam.common.search;

// 도서·리뷰 인덱스의 settings/mappings 정의. 재색인 잡도 같은 정의를 다시 쓴다
public final class SearchIndexDefinitions {

  private SearchIndexDefinitions() {}

  static final String ANALYSIS_SETTINGS =
      """
      {
        %s
        "number_of_shards": 1,
        "number_of_replicas": 0,
        "max_ngram_diff": 11,
        "analysis": {
          "tokenizer": {
            "deokhugam_nori_tokenizer": {
              "type": "nori_tokenizer",
              "decompound_mode": "mixed"
            }
          },
          "filter": {
            "deokhugam_nori_pos": {
              "type": "nori_part_of_speech",
              "stoptags": ["E", "IC", "J", "MAG", "MAJ", "SP", "SSC", "SSO", "SC", "SE",
                "XPN", "XSA", "XSN", "XSV", "UNA", "NA", "VSV"]
            },
            "deokhugam_ngram": {
              "type": "ngram",
              "min_gram": 2,
              "max_gram": 6
            },
            "deokhugam_isbn_ngram": {
              "type": "ngram",
              "min_gram": 2,
              "max_gram": 13
            }
          },
          "analyzer": {
            "ko_nori": {
              "type": "custom",
              "tokenizer": "deokhugam_nori_tokenizer",
              "filter": ["deokhugam_nori_pos", "nori_readingform", "lowercase"]
            },
            "ko_ngram": {
              "type": "custom",
              "tokenizer": "standard",
              "filter": ["lowercase", "deokhugam_ngram"]
            },
            "isbn_ngram": {
              "type": "custom",
              "tokenizer": "keyword",
              "filter": ["lowercase", "deokhugam_isbn_ngram"]
            }
          }
        }
      }
      """;

  static final String BOOK_MAPPINGS =
      """
      {
        "properties": {
          "id": {"type": "keyword"},
          "title": {
            "type": "text",
            "analyzer": "ko_nori",
            "fields": {
              "keyword": {"type": "keyword", "ignore_above": 256},
              "ngram": {"type": "text", "analyzer": "ko_ngram", "search_analyzer": "standard"}
            }
          },
          "author": {
            "type": "text",
            "analyzer": "ko_nori",
            "fields": {
              "keyword": {"type": "keyword", "ignore_above": 256},
              "ngram": {"type": "text", "analyzer": "ko_ngram", "search_analyzer": "standard"}
            }
          },
          "description": {"type": "text", "analyzer": "ko_nori"},
          "publisher": {
            "type": "text",
            "analyzer": "ko_nori",
            "fields": {"keyword": {"type": "keyword", "ignore_above": 256}}
          },
          "isbn": {
            "type": "keyword",
            "fields": {
              "ngram": {"type": "text", "analyzer": "isbn_ngram", "search_analyzer": "keyword"}
            }
          },
          "publishedDate": {"type": "date", "format": "strict_date||yyyy-MM-dd"},
          "thumbnailUrl": {"type": "keyword", "index": false},
          "reviewCount": {"type": "integer"},
          "rating": {"type": "double"},
          "createdAt": {"type": "date_nanos"},
          "updatedAt": {"type": "date_nanos"},
          "deleted": {"type": "boolean"}
        }
      }
      """;

  static final String REVIEW_MAPPINGS =
      """
      {
        "properties": {
          "id": {"type": "keyword"},
          "bookId": {"type": "keyword"},
          "bookTitle": {
            "type": "text",
            "analyzer": "ko_nori",
            "fields": {
              "keyword": {"type": "keyword", "ignore_above": 256},
              "ngram": {"type": "text", "analyzer": "ko_ngram", "search_analyzer": "standard"}
            }
          },
          "bookThumbnailUrl": {"type": "keyword", "index": false},
          "userId": {"type": "keyword"},
          "userNickname": {
            "type": "text",
            "analyzer": "ko_nori",
            "fields": {
              "keyword": {"type": "keyword", "ignore_above": 256},
              "ngram": {"type": "text", "analyzer": "ko_ngram", "search_analyzer": "standard"}
            }
          },
          "content": {"type": "text", "analyzer": "ko_nori"},
          "rating": {"type": "integer"},
          "likeCount": {"type": "integer"},
          "commentCount": {"type": "integer"},
          "createdAt": {"type": "date_nanos"},
          "updatedAt": {"type": "date_nanos"},
          "deleted": {"type": "boolean"}
        }
      }
      """;

  public static String bookIndexBody(String alias) {
    return indexBody(BOOK_MAPPINGS, alias);
  }

  public static String reviewIndexBody(String alias) {
    return indexBody(REVIEW_MAPPINGS, alias);
  }

  // 스테이징 인덱스는 라이브 Alias 대신 스테이징 Alias만 붙이고 refresh를 멈춰 Bulk 적재를 빠르게 한다
  public static String bookReindexIndexBody(String stagingAlias) {
    return reindexIndexBody(BOOK_MAPPINGS, stagingAlias);
  }

  public static String reviewReindexIndexBody(String stagingAlias) {
    return reindexIndexBody(REVIEW_MAPPINGS, stagingAlias);
  }

  private static String indexBody(String mappings, String alias) {
    return """
        {
          "settings": %s,
          "mappings": %s,
          "aliases": {"%s": {}}
        }
        """
        .formatted(settings(false), mappings, alias);
  }

  private static String reindexIndexBody(String mappings, String stagingAlias) {
    return """
        {
          "settings": %s,
          "mappings": %s,
          "aliases": {"%s": {"is_write_index": true}}
        }
        """
        .formatted(settings(true), mappings, stagingAlias);
  }

  private static String settings(boolean reindex) {
    return ANALYSIS_SETTINGS.formatted(reindex ? "\"refresh_interval\": \"-1\"," : "");
  }
}
