# DLog 1.11.0

Release notes for changes since [1.10.0](https://github.com/skarpushin/dlog/compare/1.10.0...1.11.0) — all changes are in `dlog-client`.

## New features

### `@DLogTrace` — a span per annotated method

Mark a method with `@DLogTrace("action name")` and every call to it runs in a `LogSpan` of its own, named so: nested in the span current at the time (e.g. the one of the HTTP request being served), or a root span when there is none. Everything the method logs is recorded in that span. When the method throws, the exception is logged there at WARN and thrown on unchanged, so that the span shows as failed. An empty action name defaults to `ClassName.methodName`. The annotation can be put on the implementation method or on the interface method, and an override is traced even without repeating it.

Where a failure is logged — in the span of every traced method it passes through (default), only in the innermost one, or nowhere — is set on `@EnableDLogAopBasedMethodsLogging(failureLogging = ...)` for all traced methods and on `@DLogTrace(failureLogging = ...)` for one.

Enabled with one annotation on a configuration class:

```java
@Configuration
@EnableDLogAopBasedMethodsLogging
public class AppConfig {
    // ...
}
```

No new dependencies: the interception is Spring's own proxying (`spring-aop`, which `dlog-client` already brought along via `spring-context`). Beans that are proxied already (e.g. by `@Transactional`) are not proxied twice - the span is added as the outermost advisor, so whatever the other proxy does is logged inside the span. `@Async` is the exception: it wraps the span, so an `@Async` method is traced where it runs, on the executor's thread.

Being proxy-based, it has the same limits as `@Transactional`: only methods of Spring beans are traced, and only when called through the bean (not via `this` from within the same class); private, static and final methods cannot be traced, nor can methods of a final or sealed class (such a bean is left as it is, with a warning in the log); a method returning a `CompletableFuture`, `Mono`, `Flux` etc. is traced only until it returns, not until the asynchronous work completes.
