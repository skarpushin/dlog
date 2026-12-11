package org.dlog.webapp.db.dao;

import javax.sql.DataSource;
import org.dlog.webapp.db.rows.SpanRow;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.summerb.easycrud.dao.ParameterSourceBuilder;

public class SpanRowDaoImpl implements SpanRowDao {
  private final ParameterSourceBuilder<SpanRow> parameterSourceBuilder;
  private final NamedParameterJdbcTemplate jdbcTemplate;
  private final String sqlUpdate;

  public SpanRowDaoImpl(
      DataSource dataSource, ParameterSourceBuilder<SpanRow> parameterSourceBuilder) {
    this.jdbcTemplate = new NamedParameterJdbcTemplate(dataSource);
    this.parameterSourceBuilder = parameterSourceBuilder;
    this.sqlUpdate = buildUpdateSql();
  }

  @Override
  public void update(SpanRow row) {
    jdbcTemplate.update(sqlUpdate, parameterSourceBuilder.buildParameterSource(row));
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
