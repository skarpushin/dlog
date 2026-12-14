package org.dlog.webapp.easy_crud;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import javax.sql.DataSource;
import org.dlog.webapp.config.EasyCrudConfigPostgres;
import org.dlog.webapp.db.rows.SpanRow;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.summerb.easycrud.EasyCrudService;
import org.summerb.easycrud.dao.SqlTypeOverridesDefaultImpl;
import org.summerb.easycrud.query.Query;
import org.summerb.easycrud.sql_builder.QueryToSql;

class QueryToSqlPostgresExImplTest {

  @Test
  void springMustWireChildOverrideOfParentBeanMethod() {
    AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
    ctx.getEnvironment().setActiveProfiles("db-postgresql");
    ctx.registerBean(DataSource.class, () -> new DriverManagerDataSource());
    ctx.register(EasyCrudConfigPostgres.class);
    ctx.refresh();
    try {
      assertInstanceOf(QueryToSqlPostgresExImpl.class, ctx.getBean(QueryToSql.class));
    } finally {
      ctx.close();
    }
  }

  @Test
  @SuppressWarnings("unchecked")
  void generatedSqlMustUsePlainEqualityWithoutLower() {
    QueryToSql qts = new QueryToSqlPostgresExImpl(new SqlTypeOverridesDefaultImpl());
    EasyCrudService<String, SpanRow> svc = Mockito.mock(EasyCrudService.class);

    // Trace detail page / index page filters: string equality + boolean
    Query<String, SpanRow> q = new Query<>(svc);
    q.eq("traceId", "30hrPTCQ");
    q.eq("parentSpanId", "");
    q.isFalse("noTraceId");
    MapSqlParameterSource params = new MapSqlParameterSource();
    String sql = qts.buildFilter(q, params);
    assertTrue(sql.contains("trace_id = :arg0"), sql);
    assertTrue(sql.contains("parent_span_id = :arg1"), sql);
    assertFalse(sql.contains("lower("), sql);

    // Cleanup deletes / candidate scans: IN
    Query<String, SpanRow> qIn = new Query<>(svc);
    qIn.in("traceId", Arrays.asList("a", "b"));
    String sqlIn = qts.buildFilter(qIn, new MapSqlParameterSource());
    assertTrue(sqlIn.contains("trace_id IN (:"), sqlIn);
    assertFalse(sqlIn.contains("lower("), sqlIn);

    // Action-contains filter must stay case-insensitive via ILIKE
    Query<String, SpanRow> qLike = new Query<>(svc);
    qLike.contains("action", "foo");
    String sqlLike = qts.buildFilter(qLike, new MapSqlParameterSource());
    assertTrue(sqlLike.contains("ILIKE"), sqlLike);
  }
}
