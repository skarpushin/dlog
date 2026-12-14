package org.dlog.webapp.easy_crud;

import com.google.common.base.Preconditions;
import org.summerb.easycrud.dao.SqlTypeOverrides;
import org.summerb.easycrud.query.restrictions.Like;
import org.summerb.easycrud.sql_builder.mysql.QueryToSqlMySqlImpl;
import org.summerb.easycrud.sql_builder.postgres.restrictions.LikeRestrictionToNativeSql;

public class QueryToSqlPostgresExImpl extends QueryToSqlMySqlImpl {
  public QueryToSqlPostgresExImpl() {
    super();
    // Intentionally not overriding Equals and In (unlike the parent postgres impl) - the mysql base
    // converters render plain equality which lets the existing b-tree indexes be used
    converters.put(Like.class, new LikeRestrictionToNativeSql());
  }

  public QueryToSqlPostgresExImpl(SqlTypeOverrides sqlTypeOverrides) {
    this();
    Preconditions.checkNotNull(sqlTypeOverrides, "sqlTypeOverrides required");
    this.sqlTypeOverrides = sqlTypeOverrides;
  }
}
