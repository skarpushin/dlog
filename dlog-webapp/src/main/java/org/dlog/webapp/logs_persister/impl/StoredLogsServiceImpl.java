package org.dlog.webapp.logs_persister.impl;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.dao.FileShardBlockRowService;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.db.rows.FileShardBlockRow;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.FileShard;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.StoredLogsService;
import org.dlog.webapp.metrics.StoredLogsSizeCache;
import org.springframework.transaction.annotation.Transactional;

/**
 * Deletes stored traces and file shards, see {@link StoredLogsService}. The traces which have lines
 * in a file shard are found through the block directory, which holds one row per trace and block.
 */
public class StoredLogsServiceImpl implements StoredLogsService {
  /** Holds the number of traces whose index rows one query deletes at a time. */
  private static final int TRACE_IDS_PER_DELETE = 500;

  private final SpanRowService spanRowService;
  private final ExceptionInstanceRowService exceptionInstanceRowService;
  private final ExceptionHashRowService exceptionHashRowService;
  private final FileShardBlockRowService fileShardBlockRowService;
  private final LogLinesIoService logLinesIoService;
  private final StoredLogsSizeCache sizeCache;

  public StoredLogsServiceImpl(
      SpanRowService spanRowService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      ExceptionHashRowService exceptionHashRowService,
      FileShardBlockRowService fileShardBlockRowService,
      LogLinesIoService logLinesIoService,
      StoredLogsSizeCache sizeCache) {
    this.spanRowService = spanRowService;
    this.exceptionInstanceRowService = exceptionInstanceRowService;
    this.exceptionHashRowService = exceptionHashRowService;
    this.fileShardBlockRowService = fileShardBlockRowService;
    this.logLinesIoService = logLinesIoService;
    this.sizeCache = sizeCache;
  }

  @Override
  @Transactional
  public void deleteIndexRows(Collection<String> traceIds) {
    if (traceIds.isEmpty()) {
      return;
    }
    fileShardBlockRowService.deleteByQuery(
        fileShardBlockRowService.query().in(FileShardBlockRow::getTraceId, traceIds));
    exceptionInstanceRowService.deleteByQuery(
        exceptionInstanceRowService.query().in(ExceptionInstanceRow::getTraceId, traceIds));
    spanRowService.deleteByQuery(spanRowService.query().in(SpanRow::getTraceId, traceIds));
  }

  @Override
  @Transactional
  public int deleteIndexRowsOfTracesStoredOnlyInFileShard(FileShard fileShard) {
    List<String> traceIds =
        fileShardBlockRowService.findTraceIdsStoredOnlyInFileShard(
            fileShard.getDate(), fileShard.getIndex());
    for (List<String> traceIdsPage : partition(traceIds, TRACE_IDS_PER_DELETE)) {
      deleteIndexRows(traceIdsPage);
    }
    return traceIds.size();
  }

  @Override
  @Transactional
  public void deleteFileShardIndexRows(FileShard fileShard) {
    fileShardBlockRowService.deleteByQuery(
        fileShardBlockRowService
            .query()
            .eq(FileShardBlockRow::getFileShardDate, fileShard.getDate())
            .eq(FileShardBlockRow::getFileShardIndex, fileShard.getIndex()));
  }

  private static List<List<String>> partition(Collection<String> values, int partitionSize) {
    List<String> all = new ArrayList<>(values);
    List<List<String>> ret = new ArrayList<>();
    for (int from = 0; from < all.size(); from += partitionSize) {
      ret.add(all.subList(from, Math.min(from + partitionSize, all.size())));
    }
    return ret;
  }

  @Override
  @Transactional
  public void deleteAll() {
    // EasyCrud has no method for deleting the whole table, so these queries match every row
    fileShardBlockRowService.deleteByQuery(
        fileShardBlockRowService.query().ne(FileShardBlockRow::getId, -1L));
    exceptionInstanceRowService.deleteByQuery(
        exceptionInstanceRowService.query().ne(ExceptionInstanceRow::getId, -1L));
    spanRowService.deleteByQuery(spanRowService.query().ne(SpanRow::getTraceId, "asd"));
    exceptionHashRowService.deleteByQuery(
        exceptionHashRowService.query().ne(ExceptionHashRow::getId, -1L));
    logLinesIoService.deleteAll();
    sizeCache.reset();
  }
}
