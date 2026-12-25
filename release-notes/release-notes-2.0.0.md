# DLog 2.0.0

Release notes for changes since [1.10.0](https://github.com/skarpushin/dlog/compare/1.10.0...2.0.0) — in `dlog-client`,
`dlog-shared` and the DLog server.

## New features

### `@DLogTrace` — a span per annotated method

Mark a method with `@DLogTrace("action name")` and every call to it runs in a `LogSpan` of its own, named so: nested in
the span current at the time (e.g. the one of the HTTP request being served), or a root span when there is none.
Everything the method logs is recorded in that span. When the method throws, the exception is logged there at WARN and
thrown on unchanged, so that the span shows as failed. An empty action name defaults to `ClassName.methodName`. The
annotation can be put on the implementation method or on the interface method, and an override is traced even without
repeating it.

Where an exception thrown by a traced method is logged is set with `loggingMode`: on `@EnableDLogAopBasedMethodsLogging`
for all traced methods and on `@DLogTrace` for one. `DLogExceptionLoggingMode.LOG_FIRST_OCCURRENCE`, the default, logs
an exception once, in the span of the innermost traced method it passes through. `LOG_EVERY_OCCURRENCE` logs it in the
span of every traced method it passes through, and `DO_NOT_LOG` logs it nowhere; a span then shows as failed only if
something else logs the exception in it.

Enabled with one annotation on a configuration class:

```java
@Configuration
@EnableDLogAopBasedMethodsLogging
public class AppConfig {
    // ...
}
```

No new dependencies: the interception is Spring's own proxying (`spring-aop`, which `dlog-client` already brought along
via `spring-context`). Beans that are proxied already (e.g. by `@Transactional`) are not proxied twice - the span is
added as the outermost advisor, so whatever the other proxy does is logged inside the span. `@Async` is the exception:
it wraps the span, so an `@Async` method is traced where it runs, on the executor's thread.

Being proxy-based, it has the same limits as `@Transactional`: only methods of Spring beans are traced, and only when
called through the bean (not via `this` from within the same class); private, static and final methods cannot be traced,
nor can methods of a final or sealed class (such a bean is left as it is, with a warning in the log); a method returning
a `CompletableFuture`, `Mono`, `Flux` etc. is traced only until it returns, not until the asynchronous work completes.

## Breaking changes

### Utility classes are final

`DLogConfigNettyMethods`, `DLogConfigLogbackMethods`, `AppVersionUtils` and `ExceptionUtils` are final classes with a
private constructor now, so an application can neither extend nor instantiate them. Their static methods are unchanged.

## Deprecations

- `DLogNettyControl` (since 2.0.0): the `String` constants `AUTH_OK`, `AUTH_FAILED`, `PING` and `PONG`, and the methods
  `message(String)` and `is(LogEventData, String)` are deprecated. Use the enum `DLogNettyControl.Action` with
  `message(Action)` and `is(LogEventData, Action)` instead. The values on the wire are the same.

## Behaviour changes

- `LogEventDataIo.deserialize` throws an `IllegalArgumentException` for a payload that is not valid JSON. The exception
  quotes the whole payload and has the parsing exception as its cause. The Gson exception used to be thrown after the
  whole payload was logged at ERROR.

## DLog server

### REST API of the Web UI

The endpoints of a trace are under one prefix now, and `GET /rest/spans` is removed.

| 1.10.0                                  | 2.0.0                                  |
|-----------------------------------------|----------------------------------------|
| `GET /api/trace/{traceId}/logs`         | `GET /api/traces/{traceId}/logs`       |
| `GET /api/trace/{traceId}/events`       | `GET /api/traces/{traceId}/events`     |
| `GET /rest/traces/{traceId}/spans`      | `GET /api/traces/{traceId}/spans`      |
| `GET /rest/traces/{traceId}/exceptions` | `GET /api/traces/{traceId}/exceptions` |
| `DELETE /maintenance/clear-all-logs`    | `DELETE /api/traces`                   |

### `maintenance.max-logs-size`

The limit is compared with the sum of the stored file sizes. The README and the comment in `application.properties`
promised the allocated disk space, which the server never measured.

### DLog's own logs

The server sends its own log events into itself. The Web UI lists them under the service name `dlog`: one trace per HTTP
request to the Web UI and one per invocation of the scheduled clean-up. The log events of the threads which persist logs
stay in the local log only. To switch this off, remove the `DLogAppender` from the logging configuration of the server.

### Exception hash

The exception hash is calculated from the whole stack trace of the exception chain again: the class of every exception
and every stack frame with its source location, with generated class names normalized. Since 1.9.0 the frames of the own
code packages replaced the rest of the stack trace, which grouped exceptions with different root causes into one
whenever they passed through the same own code. After the upgrade exceptions are registered under new hashes. The own
code packages now only decide which frames the filtered stack trace shows.
