# DLog 2.1.1

Release notes for changes since [2.1.0](https://github.com/skarpushin/dlog/compare/2.1.0...2.1.1) — all changes are in `dlog-client`.

## Fixes

### The record of a failed action carries the exception with Log4j2 as the SLF4J provider

`LogSpanRunner` and the proxy of a `@DLogTrace` method report an exception with one record, `Action
'<action>' failed`, written in the span of the action. With Log4j2 as the SLF4J provider
(`log4j-slf4j2-impl`) that record was written without the exception: it was passed to the fluent
logging call as an argument, and that provider takes the cause of a record only from `setCause`. The
record appeared in the log without its stack trace, and the DLog server received no chain of
exceptions for it, so the trace did not show what had failed. The exception is handed over as the
cause of the record now. With Logback as the provider the record was complete already.
