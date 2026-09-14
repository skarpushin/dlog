package org.dlog.webapp.db.rest;

import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.rows.SpanRow;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.summerb.easycrud.rest.EasyCrudRestControllerBase;

@RestController
@RequestMapping("/rest/spans")
public class SpanRestController
    extends EasyCrudRestControllerBase<String, SpanRow, SpanRowService> {
  public SpanRestController(SpanRowService service) {
    super(service);
  }
}
