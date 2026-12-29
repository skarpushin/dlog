package org.dlog.webapp.db.dao;

import com.google.common.base.Preconditions;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.dlog.webapp.db.rows.FileShardBlockRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;

public class FileShardBlockRowDaoImpl implements FileShardBlockRowDao {
  private static final String INSERT_BLOCK =
      """
      INSERT INTO file_shard_blocks
          (file_shard_date, file_shard_index, block_offset, compressed_size, trace_id)
      VALUES (?, ?, ?, ?, ?)
      """;

  private final JdbcTemplate jdbcTemplate;

  public FileShardBlockRowDaoImpl(DataSource dataSource) {
    this.jdbcTemplate = new JdbcTemplate(dataSource);
  }

  @Override
  public void insertBlocks(List<FileShardBlockRow> rows) {
    Preconditions.checkNotNull(rows, "rows must not be null");
    if (rows.isEmpty()) {
      return;
    }
    List<Object[]> args = new ArrayList<>(rows.size());
    for (FileShardBlockRow row : rows) {
      args.add(
          new Object[] {
            new SqlParameterValue(Types.DATE, row.getFileShardDate()),
            row.getFileShardIndex(),
            row.getBlockOffset(),
            row.getCompressedSize(),
            row.getTraceId()
          });
    }
    jdbcTemplate.batchUpdate(INSERT_BLOCK, args);
  }
}
