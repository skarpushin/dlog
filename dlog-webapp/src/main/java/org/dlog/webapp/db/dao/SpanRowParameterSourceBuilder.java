package org.dlog.webapp.db.dao;

import org.dlog.webapp.db.rows.SpanRow;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.summerb.easycrud.dao.ParameterSourceBuilder;

public class SpanRowParameterSourceBuilder implements ParameterSourceBuilder<SpanRow> {
  @Override
  public SqlParameterSource buildParameterSource(SpanRow spanRow) {
    MapSqlParameterSource ret = new MapSqlParameterSource();
    ret.addValue("id", spanRow.getId());
    ret.addValue(
        "parent_span_id", spanRow.getParentSpanId() == null ? "" : spanRow.getParentSpanId());
    ret.addValue("trace_id", spanRow.getTraceId());
    ret.addValue("started_at", spanRow.getStartedAt());
    ret.addValue("finished_at", spanRow.getFinishedAt());
    ret.addValue("service_name", spanRow.getServiceName());
    ret.addValue("service_version", spanRow.getServiceVersion());
    ret.addValue("node_ip", spanRow.getNodeIp());
    ret.addValue("node_name", spanRow.getNodeName());
    ret.addValue("action", spanRow.getAction());
    ret.addValue("user_id", spanRow.getUserId());
    ret.addValue("ip", spanRow.getIp());
    ret.addValue("tenant_id", spanRow.getTenantId());
    ret.addValue("has_exception", spanRow.isHasException());
    ret.addValue("no_trace_id", spanRow.isNoTraceId());
    return ret;
  }
}
