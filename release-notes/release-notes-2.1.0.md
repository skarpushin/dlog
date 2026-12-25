# DLog 2.1.0

Release notes for changes since [2.0.0](https://github.com/skarpushin/dlog/compare/2.0.0...2.1.0) — all changes are in `dlog-client`.

## New features

### `@DLogTrace`: the level of the exception record and whether the exception is rethrown

`@DLogTrace` accepts two more attributes. Each applies to the one method that carries it; nothing changes for a method
that leaves both at their defaults.

| Attribute                  | Values                                                                        | Default   | Effect on an exception thrown by the method                                    |
|----------------------------|-------------------------------------------------------------------------------|-----------|--------------------------------------------------------------------------------|
| `exceptionLogLevel`        | any `org.slf4j.event.Level`                                                   | `WARN`    | the level of the record that reports the exception                             |
| `exceptionHandling`        | `DLogExceptionHandling.RETHROW`, `DLogExceptionHandling.NO_THROW`             | `RETHROW` | `NO_THROW` writes the record and ends the call there: the method returns `null` |

```java
@DLogTrace(value = "send email", exceptionHandling = DLogExceptionHandling.NO_THROW)
public String sendEmail(long userId) { ... }

@DLogTrace(value = "reserve stock", exceptionLogLevel = org.slf4j.event.Level.ERROR)
public void reserve(long itemId) { ... }
```

`NO_THROW` needs a method that returns `void` or a reference type, because `null` is the only value it returns in place
of a result. When the method returns a primitive type, the bean cannot be created; the `IllegalStateException` that fails
the creation of the bean names the method.

### `LogSpanRunner`: the level of the exception record and the logger it goes to

| Method                                    | Effect on the record that reports an exception                                 |
|-------------------------------------------|---------------------------------------------------------------------------------|
| `withLogLevel(org.slf4j.event.Level level)` | the level of every exception the runner logs, rethrown or not                   |
| `withLogger(Class<?> clazz)`                | the logger of the given class reports the exception, not the one of `LogSpanRunnerImpl` |
| `withLogger(org.slf4j.Logger logger)`       | the given logger reports the exception, not the one of `LogSpanRunnerImpl`                |

By default a runner logs a rethrown exception at `WARN` and a swallowed one (`…NoThrow`) at `ERROR`. Every method of the table
changes the runner it is called on and returns that runner, so that they can be chained.

```java
DLogContextHolder.nestedSpanRunner()
    .withLogger(OrderService.class)
    .withLogLevel(org.slf4j.event.Level.ERROR)
    .run("load order", () -> ...);
```
