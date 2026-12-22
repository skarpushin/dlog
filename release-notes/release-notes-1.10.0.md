# DLog 1.10.0

Release notes for changes since [1.9.0](https://github.com/skarpushin/dlog/compare/1.9.0...1.10.0) — all changes are in `dlog-client`.

## New features

### `LogSpanRunner` — run work in spans without manual open/close

`DLogContextHolder` now offers two helpers that remove the boilerplate of opening and closing spans, and make it safe to continue spans on other threads:

- `DLogContextHolder.sameSpanRunner()` — run work in the span that was current when the runner was obtained (e.g. continue the span on another thread).
- `DLogContextHolder.nestedSpanRunner()` — run work in a new child span of the current one.

With no span current, a fresh root span is used either way. The runner is bound to the span captured at creation time, so consumer code never has to close the span. API (see `LogSpanRunner`):

- `run(action, work)` / `runChecked(...)` — failures are logged in the span at WARN and rethrown
- `runNoThrow(...)` — failures are logged at ERROR and end there
- `wrap(...)` / `wrapNoThrow(...)` — produce a `Runnable` to hand to another thread
- `runOnCompletion(...)` / `runNoThrowOnCompletion(...)` — produce a `BiConsumer` for `CompletableFuture.whenComplete` / `handle`

### `DLogTaskDecorator` — decorating `@Scheduled` methods the modern way

New `TaskDecorator` implementation (`org.dlog.client.code.runnables.DLogTaskDecorator`) that wraps every invocation of `@Scheduled` methods (and any other task on the same `TaskScheduler`) in a DLog `LogSpan`, with a fresh span per invocation.

Recommended since Spring Framework 6.2 / Spring Boot 3.4, which made `TaskDecorator` consistently available on `TaskScheduler` variants. Unlike the old wrapper it does not replace the application's scheduler: Spring Boot's auto-configured scheduler is kept, including `spring.task.scheduling.*` settings and graceful shutdown:

```java
@Bean
ThreadPoolTaskSchedulerCustomizer dLogTaskDecorator() {
    return taskScheduler -> taskScheduler.setTaskDecorator(new DLogTaskDecorator());
}
```

Plain Spring can define its own `TaskScheduler` bean and call `setTaskDecorator(new DLogTaskDecorator())`.

## Deprecations

- `ScheduledExecutorServiceWrapper` is deprecated (since 1.10.0). Spring only resolves a `ScheduledExecutorService` bean for `@Scheduled` methods as a last resort — any `TaskScheduler` bean silently disables it, and providing the bean forces Boot's scheduling auto-configuration to back off. Kept for Spring versions older than 6.2; use `DLogTaskDecorator` instead.
