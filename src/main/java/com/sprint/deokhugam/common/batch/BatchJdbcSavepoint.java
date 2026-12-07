package com.sprint.deokhugam.common.batch;

import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class BatchJdbcSavepoint {

  private final JdbcTemplate jdbc;

  // PostgreSQL은 실패한 문장을 되돌려야 같은 청크 트랜잭션에서 재시도할 수 있다
  public <T> T execute(Supplier<T> operation) {
    return jdbc.execute(
        (ConnectionCallback<T>)
            connection -> {
              Savepoint savepoint = connection.setSavepoint();
              T result;
              try {
                result = operation.get();
              } catch (RuntimeException failure) {
                try {
                  connection.rollback(savepoint);
                  connection.releaseSavepoint(savepoint);
                } catch (SQLException rollbackFailure) {
                  rollbackFailure.addSuppressed(failure);
                  throw rollbackFailure;
                }
                throw failure;
              }
              connection.releaseSavepoint(savepoint);
              return result;
            });
  }
}
