package org.dlog.webapp.db.dao;

import com.google.common.base.Preconditions;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Inserts the exception instance rows through JDBC, because EasyCrud has no batch create. */
public class ExceptionInstanceRowDaoImpl implements ExceptionInstanceRowDao {
  private static final String INSERT_EXCEPTION_INSTANCES =
      """
      INSERT INTO exception_instances
          (exception_id, seen_at, trace_id, span_id, user_id, service_name, service_version, action)
      VALUES (?, ?, ?, ?, ?, ?, ?, ?)
      """;

  private final JdbcTemplate jdbcTemplate;
  private final TransactionTemplate transactionTemplate;

  public ExceptionInstanceRowDaoImpl(
      DataSource dataSource, PlatformTransactionManager transactionManager) {
    Preconditions.checkNotNull(dataSource, "dataSource must not be null");
    Preconditions.checkNotNull(transactionManager, "transactionManager must not be null");
    this.jdbcTemplate = new JdbcTemplate(dataSource);
    this.transactionTemplate = new TransactionTemplate(transactionManager);
  }

  @Override
  public void insertAll(List<ExceptionInstanceRow> rows) {
    Preconditions.checkNotNull(rows, "rows must not be null");
    if (rows.isEmpty()) {
      return;
    }
    List<Object[]> args = new ArrayList<>(rows.size());
    for (ExceptionInstanceRow row : rows) {
      args.add(
          new Object[] {
            row.getExceptionId(),
            row.getSeenAt(),
            row.getTraceId(),
            row.getSpanId(),
            row.getUserId(),
            row.getServiceName(),
            row.getServiceVersion(),
            row.getAction()
          });
    }
    transactionTemplate.executeWithoutResult(
        status -> jdbcTemplate.batchUpdate(INSERT_EXCEPTION_INSTANCES, args));
  }
}
