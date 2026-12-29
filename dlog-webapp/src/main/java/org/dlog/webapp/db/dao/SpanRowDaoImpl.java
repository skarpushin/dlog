package org.dlog.webapp.db.dao;

import com.google.common.base.Preconditions;
import java.util.List;
import javax.sql.DataSource;
import org.dlog.webapp.db.rows.SpanRow;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.summerb.easycrud.dao.ParameterSourceBuilder;

public class SpanRowDaoImpl implements SpanRowDao {
  private static final String SQL_INSERT =
      """
      INSERT INTO spans
          (id, parent_span_id, trace_id, started_at, finished_at, service_name, service_version,
          node_ip, node_name, action, user_id, ip, has_exception, no_trace_id, tenant_id)
      VALUES
          (:id, :parent_span_id, :trace_id, :started_at, :finished_at, :service_name, :service_version,
          :node_ip, :node_name, :action, :user_id, :ip, :has_exception, :no_trace_id, :tenant_id)
      """;

  private final ParameterSourceBuilder<SpanRow> parameterSourceBuilder;
  private final NamedParameterJdbcTemplate jdbcTemplate;
  private final TransactionTemplate transactionTemplate;
  private final String sqlUpdate;

  public SpanRowDaoImpl(
      DataSource dataSource,
      ParameterSourceBuilder<SpanRow> parameterSourceBuilder,
      PlatformTransactionManager transactionManager) {
    Preconditions.checkNotNull(dataSource, "dataSource must not be null");
    Preconditions.checkNotNull(parameterSourceBuilder, "parameterSourceBuilder must not be null");
    Preconditions.checkNotNull(transactionManager, "transactionManager must not be null");
    this.jdbcTemplate = new NamedParameterJdbcTemplate(dataSource);
    this.parameterSourceBuilder = parameterSourceBuilder;
    this.transactionTemplate = new TransactionTemplate(transactionManager);
    this.sqlUpdate = buildUpdateSql();
  }

  @Override
  public void createAll(List<SpanRow> rows) {
    Preconditions.checkNotNull(rows, "rows must not be null");
    if (rows.isEmpty()) {
      return;
    }
    transactionTemplate.executeWithoutResult(
        status -> jdbcTemplate.batchUpdate(SQL_INSERT, parameterSourcesOf(rows)));
  }

  @Override
  public void updateAll(List<SpanRow> rows) {
    Preconditions.checkNotNull(rows, "rows must not be null");
    if (rows.isEmpty()) {
      return;
    }
    transactionTemplate.executeWithoutResult(
        status -> jdbcTemplate.batchUpdate(sqlUpdate, parameterSourcesOf(rows)));
  }

  @Override
  public void update(SpanRow row) {
    jdbcTemplate.update(sqlUpdate, parameterSourceBuilder.buildParameterSource(row));
  }

  private SqlParameterSource[] parameterSourcesOf(List<SpanRow> rows) {
    SqlParameterSource[] ret = new SqlParameterSource[rows.size()];
    for (int i = 0; i < rows.size(); i++) {
      ret[i] = parameterSourceBuilder.buildParameterSource(rows.get(i));
    }
    return ret;
  }

  static String buildUpdateSql() {
    return "UPDATE spans "
        + "SET parent_span_id = :parent_span_id, started_at = :started_at, finished_at = :finished_at,"
        + " service_name = :service_name, service_version = :service_version, node_ip = :node_ip,"
        + " node_name = :node_name, action = :action, "
        + "user_id = :user_id, ip = :ip, tenant_id = :tenant_id, has_exception = :has_exception,"
        + " no_trace_id = :no_trace_id"
        + " WHERE id = :id";
  }
}
