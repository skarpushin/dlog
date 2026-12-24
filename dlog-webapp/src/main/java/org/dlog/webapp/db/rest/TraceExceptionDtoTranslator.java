package org.dlog.webapp.db.rest;

import java.time.ZoneId;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.utils.TimestampFormat;

/**
 * Translates exception instance rows into the DTOs served by {@link TraceExceptionsRestController},
 * which explains what each served item carries.
 */
public final class TraceExceptionDtoTranslator {
  private TraceExceptionDtoTranslator() {}

  /**
   * @param instance the exception instance to translate
   * @param hashRow the exception hash the instance belongs to; when {@code null}, the translated
   *     DTO carries no message chain example
   * @param tz timezone {@code seenAt} of the instance is rendered in
   * @return the DTO served instead of {@code instance}
   */
  public static TraceExceptionDto toTraceExceptionDto(
      ExceptionInstanceRow instance, ExceptionHashRow hashRow, ZoneId tz) {
    TraceExceptionDto ret = new TraceExceptionDto();
    ret.setExceptionId(instance.getExceptionId());
    ret.setSeenAt(TimestampFormat.format(instance.getSeenAt(), tz));
    ret.setTraceId(instance.getTraceId());
    ret.setSpanId(instance.getSpanId());
    ret.setUserId(instance.getUserId());
    ret.setServiceName(instance.getServiceName());
    ret.setServiceVersion(instance.getServiceVersion());
    ret.setAction(instance.getAction());
    if (hashRow != null) {
      ret.setMessageChainExample(hashRow.getMessageChainExample());
    }
    return ret;
  }
}
