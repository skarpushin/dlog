# DLog Client for Java Spring Applications

A client application is an application that sends logs to DLog. This document walks through the
one-time integration of the `dlog-client` library into a Java Spring application, the client-side
tunables and manual span/trace ID handling. If you do not have a DLog server running yet, you can
start one locally with Docker; see
[Running DLog locally from sources](README-server-running-from-sources.md). The project overview is
in [README.md](README.md).

## One-time configuration

### Step 1: Add the Maven dependency

```xml
<dependencies>
    <dependency>
        <groupId>com.github.skarpushin</groupId>
        <artifactId>dlog-client</artifactId>
        <version>2.1.1</version>
    </dependency>
</dependencies>
```

The latest published version is shown here:
https://central.sonatype.com/artifact/com.github.skarpushin/dlog-client

### Step 1.1: Alternative: import the `dlog-bom` into `dependencyManagement`

Instead of pinning the version of every DLog artifact you depend on, import `dlog-bom` into the
`dependencyManagement` section: it aligns all DLog artifacts (`dlog-client`, `dlog-shared`) to a
single version.

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>com.github.skarpushin</groupId>
            <artifactId>dlog-bom</artifactId>
            <version>2.1.1</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
```

Then declare the dependencies without versions:

```xml
<dependencies>
    <dependency>
        <groupId>com.github.skarpushin</groupId>
        <artifactId>dlog-client</artifactId>
    </dependency>
</dependencies>
```

**Note:** The BOM manages only the DLog artifacts themselves. Versions of third-party libraries
used by `dlog-client` (like Netty) still come from whatever manages your dependencies; see the
section below if you use `spring-boot-dependencies`.

### Step 1.2: When using `spring-boot-dependencies` in `dependencyManagement`

When your application imports `spring-boot-dependencies` into its `dependencyManagement` section,
that BOM also fixes the versions of the third-party libraries that `dlog-client` depends on. If the
BOM is older than the one DLog is built with, the Netty version it manages may be too old. In that
case, add the Netty artifacts to the `dependencyManagement` section yourself.

Required versions:

* `netty.version` = `4.1.108.Final` (it could be a bit lower, but not significantly). DLog 2.1.1
  itself is built with Netty `4.1.118.Final`, the version managed by Spring Boot `3.4.3`.

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-dependencies</artifactId>
            <version>${spring-boot.version}</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>

        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-buffer</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-codec</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-common</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-handler</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-resolver</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-transport</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-transport-native-unix-common</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-transport-native-epoll</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-transport-native-kqueue</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-transport-rxtx</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-transport-sctp</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-transport-udt</artifactId>
            <version>${netty.version}</version>
        </dependency>
    </dependencies>
</dependencyManagement>
```

### Step 2: Add servlet filter to one of your Spring Configuration classes

```java
@Bean
public FilterRegistrationBean<DLogServletFilter> dLogServletFilter() {
    return DLogConfigServletMethods.servletFilter();
}
```

The filter opens a root span or, when the request carries the `X-DLog-TraceID` header, a nested
span. It also populates basic insights on the span, such as the action (HTTP method and URL) and
the client IP address, and it returns the trace ID and the span ID to the caller in the response
headers `X-DLog-TraceID` and `X-DLog-SpanID`.

### Step 3: Add LogEventSender and configure DLogAppender

**Note:** You might want to disable this configuration for local development environments by
default. For example, add a `dlog` profile and use it to initialize the beans conditionally.

**Note:** Customize the `MicroserviceExecutionInfo` bean initialization so that it provides actual
information. Below is an opinionated version based on the `git-commit-id-plugin` Maven plugin.

```java
@Configuration
public class DLogConfig {
    @Bean
    @Profile("dlog")
    MicroserviceExecutionInfo microserviceExecutionInfo(
            @Value("${git.branch}") String branch,
            @Value("${git.commit.id.abbrev}") String commit) {
        return new MicroserviceExecutionInfoStaticImpl(
                "TODO: Put your service name here",
                branch + "-" + commit,
                null, // optional; the server fills in the IP address of the node itself
                // This works on Linux; on Windows use System.getenv("COMPUTERNAME")
                System.getenv("HOSTNAME"));
    }

    @Bean
    @Profile("dlog")
    LogEventSender logEventSender(
            @Value("${dlog.server.host}") String host,
            @Value("${dlog.server.port}") int port,
            @Value("${dlog.server.user}") String user,
            @Value("${dlog.server.password}") String password,
            MicroserviceExecutionInfo microserviceExecutionInfo) {

        return DLogConfigNettyMethods.buildNettySender(
                host, port, user, password, microserviceExecutionInfo);
    }

    /** Exposes the pending queue size of the appender through the health endpoint. */
    @Bean
    @Profile("dlog")
    DLogAppenderHealthIndicator dLogAppenderHealthIndicator() {
        return new DLogAppenderHealthIndicator();
    }

    @Bean
    @Profile("!dlog")
    String disableDLog() {
        // DLog has to be disabled explicitly when it is not needed.
        DLogAppender.INSTANCE.disable();
        return "ok";
    }

    @Bean
    @Profile("dlog")
    DLogCloserOnApplicationStartFailure closeDLogOnAppStartFailure() {
        return new DLogCloserOnApplicationStartFailure();
    }
}
```

`dlog.server.user` and `dlog.server.password` hold an ingestion credential of the DLog server: the
username and the password of one of the credentials managed on the **Credentials** page of its Web
UI (see
[Ingestion credentials](README-server-configuration.md#ingestion-credentials)). The server refuses
a connection whose credentials do not match a stored one.

The example uses the Log4j2 appender. For Logback, change these three places:

| What             | Log4j2                                         | Logback                                                         |
|------------------|------------------------------------------------|-----------------------------------------------------------------|
| Build the sender | `DLogConfigNettyMethods.buildNettySender(...)` | `DLogConfigLogbackMethods.buildNettySender(...)`                |
| Health indicator | `new DLogAppenderHealthIndicator()`            | `new DLogAppenderHealthIndicator(DLogAppenderLogback.INSTANCE)` |
| Disable          | `DLogAppender.INSTANCE.disable()`              | `DLogAppenderLogback.INSTANCE.disable()`                        |

Everything else stays exactly the same for both backends: the servlet filter,
`MicroserviceExecutionInfo` and trace propagation. The appender is instantiated by the logging
framework during configuration initialization (earlier than Spring beans are created), so it starts
buffering events immediately and delivers them once the sender is wired.

**Note:** `DLogAppenderHealthIndicator` accepts either backend: call it without arguments for the
Log4j2 `DLogAppender.INSTANCE`, or pass any appender implementing `LogEventBufferMetrics` (both
appenders do).

### Step 3.1: Adjust the way version information is resolved

The example above uses git information. In order for this information to be resolved, you can use
a Maven build plugin like this:

```xml
<plugin>
    <groupId>pl.project13.maven</groupId>
    <artifactId>git-commit-id-plugin</artifactId>
    <version>4.9.10</version>
    <executions>
        <execution>
            <id>get-the-git-infos</id>
            <goals>
                <goal>revision</goal>
            </goals>
            <phase>initialize</phase>
        </execution>
    </executions>
    <configuration>
        <generateGitPropertiesFile>true</generateGitPropertiesFile>
        <generateGitPropertiesFilename>
            ${project.build.outputDirectory}/git.properties
        </generateGitPropertiesFilename>
        <includeOnlyProperties>
            <includeOnlyProperty>^git.build.(time|version)$</includeOnlyProperty>
            <includeOnlyProperty>^git.commit.id.(abbrev|full)$</includeOnlyProperty>
            <includeOnlyProperty>^git.branch$</includeOnlyProperty>
        </includeOnlyProperties>
        <commitIdGenerationMode>full</commitIdGenerationMode>
    </configuration>
</plugin>
```

Then make sure the `git.properties` file is loaded. Add this annotation to your configuration
class:

```java
@Configuration
@PropertySource(value = "classpath:/git.properties")
public class YourConfig {
    // ...
}
```

**Note:** If your build fails locally, run `mvn git-commit-id:revision`; it generates the missing
`git.properties` file.

### Step 4: Spring Security: Augment configuration to include User into Log insights

Register the `DLogUserToLogContextFilter` bean:

```java
@Bean
public DLogUserToLogContextFilter dLogUserToLogContextFilter() {
    return new DLogUserToLogContextFilter();
}

// This is needed to avoid registering this bean in the servlet filter chain too.
@Bean
public FilterRegistrationBean<DLogUserToLogContextFilter> dLogUserToLogContextFilterRegistration(
        DLogUserToLogContextFilter filter) {
    FilterRegistrationBean<DLogUserToLogContextFilter> ret = new FilterRegistrationBean<>();
    ret.setFilter(filter);
    ret.setEnabled(false);
    return ret;
}
```

Augment the `HttpSecurity` configuration like this:

```java
addFilterAfter(dLogUserToLogContextFilter, SessionManagementFilter .class);
```

**Important:** `dLogUserToLogContextFilter` must be placed **after** the security context is
initialized. If you use JWT authorization, put this filter after the JWT authorization filter of
your choice.

The filter sets the user name on the current span when the principal is a `UserDetails`. If you
want the user name to be resolved differently, write your own filter that sets it through
`DLogContextHolder.get().setUser(...)` and register that filter instead.

**Alternative for Log4j2:** instead of declaring the beans of Steps 2, 3 and 4 yourself, extend
`DLogConfigDirectAccessTemplate` and implement its `getServiceName()`. It declares all of them (you
still add the user filter to your `HttpSecurity` configuration yourself), the version information
bean of Step 3.1 included, and reads the same `dlog.server.*`, `git.branch` and
`git.commit.id.abbrev` properties. It switches DLog with the property `feature.distributed-logging`:
while the property is missing or `false`, the appender is disabled.

### Step 5: Augment Log4J2 logger configuration

Add the `packages` attribute to the `Configuration` element:

```xml
<Configuration packages="org.dlog.client.appender.log4j2">
```

Define the appender:

```xml
<Appenders>
    <DLogAppender name="dlog"/>
</Appenders>
```

Use the appender as any other appender:

```xml
<Root level="info">
    <!-- Only errors go to the console in this default production setting. -->
    <AppenderRef ref="Console" level="error"/>
    <AppenderRef ref="dlog"/>
</Root>
```

**Note:** For local development you might want an alternative logging configuration that is more
verbose on the console.

### Step 5 (alternative): If your application uses Logback (Spring Boot's default)

Spring Boot applications log through Logback by default. In that case skip the Log4j2 configuration
above and declare the DLog appender in `logback.xml` instead:

```xml
<configuration>
    <appender name="CONSOLE" class="ch.qos.logback.core.ConsoleAppender">
        <encoder>
            <pattern>%d{HH:mm:ss.SSS} [%thread] %-5level %logger{36} - %msg%n</pattern>
        </encoder>
    </appender>

    <appender name="dlog" class="org.dlog.client.appender.logback.DLogAppenderLogback"/>

    <root level="info">
        <appender-ref ref="CONSOLE"/>
        <appender-ref ref="dlog"/>
    </root>
</configuration>
```

Inject the dependencies with the Logback-specific helper, as the table in Step 3 shows.

**Note:** DLog writes the context of the open span into the SLF4J MDC, under the keys
`DLOG_TRACE_ID`, `DLOG_SPAN_ID`, `DLOG_PARENT_SPAN_ID`, `DLOG_ACTION`, `DLOG_USER`, `DLOG_IP` and
`DLOG_TENANT_ID`. The pattern of any of your appenders can print it, for example with
`%X{DLOG_TRACE_ID}`.

## Client-side tunables

Client-side tunables are public fields of the `DLogAppender` (Log4j2) or `DLogAppenderLogback`
(Logback) appender; both appenders share the same async dispatch core and are wired as described in
[One-time configuration](#one-time-configuration):

* `tooManyPendingMessagesThreshold` (`20000`): when more events than this are pending dispatch, the
  oldest queued events are discarded. The appender never blocks the application thread.
* `sendBatchSize` (`256`): the maximum number of events grouped into one sender submission.
* `delayWhenSenderNotReadyMillis` (`100`): how long the appender waits before it offers the sender
  events again while the sender is temporarily not ready.
* `delayWhenSendFailedMillis` (`5000`): the same wait after a submission has failed.
* The Netty sender has fixed bounds: at most `1024` outstanding writes, `32`/`128` KiB write-buffer
  watermarks, a `5` s connect timeout, a `10` s authentication response timeout, a `10` s per-write
  timeout, a heartbeat ping every `5` s (the channel is considered unhealthy after `15` s without a
  pong) and a reconnect backoff that starts at `250` ms and doubles up to `30` s.

## How to open a span

Usually you do not have to open a span yourself; a span is opened for you:

* **per HTTP request**: by the servlet filter from
  [Step 2](#step-2-add-servlet-filter-to-one-of-your-spring-configuration-classes), a root span or
  a nested one when the request carries `X-DLog-TraceID`;
* **per invocation of a `@DLogTrace` method**: see
  [Auto-creation of LogSpan for annotated methods](#auto-creation-of-logspan-for-annotated-methods-spring);
* **per invocation of a `@Scheduled` method**: see
  [Auto-creation of LogSpan for @Scheduled methods](#auto-creation-of-logspan-for-scheduled-methods).

Anywhere else (threads you spawn, message listeners, a fragment you want to see on its own), open
the span yourself and close it afterwards, preferably with try-with-resources:

```java
try(LogSpan ignored = DLogContextHolder.newSpan("custom action name")){
        // ... your code goes here
        }
```

Try-with-resources is needed so that the span is automatically closed and the thread locals are
cleaned up. The span is closed as soon as the execution leaves the `try` block: a `catch` block is
not covered by the same span. `newSpan` nests the span in the span which is current on the thread
and opens a root span when there is none; `DLogContextHolder.rootSpan("custom action name")` opens
a root span even when another span is current, which starts a trace of its own. Besides the action,
a span carries the user (`setUser`, see Step 4), the IP address of the client (`setIP`, set by the
servlet filter from the request) and the tenant ID (`setTenantId`; see [Tenant ID](#tenant-id)).

When you receive correlation data from outside (for example `X-DLog-TraceID` / `X-DLog-ParentSpanID`
headers of an incoming request, or an event/message envelope), you can continue that trace by
opening a nested span based only on the received `traceId` and `parentSpanId`. The ID of the new
span is generated automatically:

```java
try(LogSpan ignored = DLogContextHolder.nestedSpan(receivedTraceId, receivedParentSpanId, "custom action name")){
        // ... your code goes here
        }
```

To run a piece of work in a span without opening and closing it by hand:

* `DLogContextHolder.nestedSpanRunner()` (a child of the current span) or `sameSpanRunner()` (that
  span again): the `LogSpanRunner` it returns has `run`, `wrap` and `runOnCompletion` variants, each
  with a `NoThrow` twin. When there is no current span, a root span is opened. The record that
  reports an exception is configured on the runner, by calling either of these before running work:
    * `withLogLevel(org.slf4j.event.Level)`: the level of every exception record. By default `WARN`
      when the exception is rethrown and `ERROR` when it is not (`NoThrow`).
    * `withLogger(Class)` or `withLogger(org.slf4j.Logger)`: the logger of that class, or the logger
      given, reports the exceptions instead of the logger of `LogSpanRunnerImpl`.
* `DLogRunnableWrapper` / `DLogCallableWrapper` (or `WrapperFactoryDLogImpl` as a `WrapperFactory`),
  for a `Runnable` / `Callable` handed to an executor: a root span per run, or whatever
  `Supplier<LogSpan>` is passed instead, for example `DLogContextHolder.NEW_SPAN`. The span is named
  after the task (`ClassName@hashCode`) unless the task implements `HasDLogActionName`.

### Auto-creation of LogSpan for annotated methods (Spring)

Enable the wrapping once, on any of your configuration classes:

```java
@Configuration
@EnableDLogAopBasedMethodsLogging
public class AppConfig {
    // ...
}
```

Then mark the methods you want to see as spans of their own:

```java
@DLogTrace("process order")
public Order processOrder(long orderId) {
    // ...
}
```

Every call to such a method runs in a `LogSpan` named as given: nested in the span current at the
time (for example the one of the HTTP request being served), or a root span when there is none.
Everything the method logs is recorded in that span. An empty action name defaults to
`ClassName.methodName`. The annotation is looked up on the method and, if it carries none, on the
method it overrides (in a base class or in an interface), so either the implementation or the
interface method can carry it; an annotation composed of `@DLogTrace` counts as well.

Nothing to add to your dependencies: the interception uses Spring's own proxying, which
`dlog-client` already brings along.

#### Where an exception is logged

A span shows as failed only through a log record carrying the exception, so the exception thrown by
a traced method is logged in the span. Where it is logged is set for all traced methods on
`@EnableDLogAopBasedMethodsLogging(loggingMode = ...)` and for one method on
`@DLogTrace(loggingMode = ...)`:

| `DLogExceptionLoggingMode`       | Logged in the span of                                                                                              |
|----------------------------------|--------------------------------------------------------------------------------------------------------------------|
| `LOG_FIRST_OCCURRENCE` (default) | the innermost traced method that logs exceptions: one record per exception, where it originated                    |
| `LOG_EVERY_OCCURRENCE`           | every traced method the exception passes through: all of them show as failed, each with the full stack trace       |
| `DO_NOT_LOG`                     | none of the traced methods: the span shows as failed only if something else logs the exception in it               |
| `DEFAULT`                        | on `@DLogTrace`, the `@EnableDLogAopBasedMethodsLogging` setting; on the annotation itself, `LOG_FIRST_OCCURRENCE` |

Two more attributes of `@DLogTrace` set the record itself and what happens to the exception
afterwards; both apply to the one method that carries them:

| Attribute           | Values                                                            | Default   | Effect                                                                                                       |
|---------------------|-------------------------------------------------------------------|-----------|--------------------------------------------------------------------------------------------------------------|
| `exceptionLogLevel` | any `org.slf4j.event.Level`                                       | `WARN`    | the level of the record                                                                                      |
| `exceptionHandling` | `DLogExceptionHandling.RETHROW`, `DLogExceptionHandling.NO_THROW` | `RETHROW` | `NO_THROW` ends the call with the record written: the exception is not thrown, and the method returns `null` |

The record goes to the logger of the class the method is declared in. If that logger has the level
of the record disabled, the record is dropped and the span does not show the exception.

`NO_THROW` needs a method that returns `void` or a reference type, because `null` is the only value
it can return in place of a result. When the method returns a primitive type, the bean cannot be
created; the `IllegalStateException` that fails its creation names the method.

**Note:** Being proxy-based, it has the same limits as `@Transactional`:

* only methods of Spring beans are traced, and only when called through the bean; a call via `this`
  from within the same class is not traced.
* private, static and final methods cannot be traced, nor can methods of a final or sealed class:
  such a bean is left as it is, with a warning in the log at startup.
* a method returning a `CompletableFuture`, `Mono`, `Flux` and the like is traced only until it
  returns, not until the asynchronous work completes. For those, open the span where the work runs,
  for example with `DLogContextHolder.nestedSpanRunner()`. An `@Async` method is traced where it
  runs, on the executor's thread.

The span wraps whatever the other proxies of the bean do (a `@Transactional` method's transaction,
its commit included) and is itself wrapped by `@Async`. That is the order of
`DLogTraceBeanPostProcessor` among Spring's post-processors, which
`@EnableDLogAopBasedMethodsLogging(order = ...)` can change; see its javadoc before doing so.

**Note:** Instead of `@EnableDLogAopBasedMethodsLogging` you can register the post-processor it
registers yourself:

```java
@Bean
static DLogTraceBeanPostProcessor dLogTraceBeanPostProcessor() {
    return new DLogTraceBeanPostProcessor();
}
```

### Auto-creation of LogSpan for @Scheduled methods

If your application uses `@EnableScheduling`, decorate the `TaskScheduler` used for `@Scheduled`
methods with `DLogTaskDecorator` (since Spring Framework 6.2 / Spring Boot 3.4, which supports
`TaskDecorator` on `TaskScheduler` implementations).

In Spring Boot applications, decorate the auto-configured scheduler (keeping its
`spring.task.scheduling.*` settings) with a customizer bean:

```java
@Bean
ThreadPoolTaskSchedulerCustomizer dLogTaskDecorator() {
    return taskScheduler -> taskScheduler.setTaskDecorator(new DLogTaskDecorator());
}
```

Or define the `TaskScheduler` bean yourself (plain Spring):

```java
@Configuration
@EnableScheduling
public class SchedulerConfig {
    @Bean
    TaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler taskScheduler = new ThreadPoolTaskScheduler();
        taskScheduler.setPoolSize(16); // TODO: adjust it to the needs of your application
        taskScheduler.setThreadNamePrefix("sched-");
        taskScheduler.setTaskDecorator(new DLogTaskDecorator());
        return taskScheduler;
    }
}
```

**Note:** By default the generated action names are pretty long and sometimes not descriptive
enough, so it is recommended to adjust the action name in the first line of your scheduled method:

```java
@Scheduled(fixedDelay = 2000)
public void yourScheduledMethod() {
    DLogContextHolder.get().setAction("Your background task name");
    // ...
}
```

**Note:** On Spring versions older than 6.2 (where `TaskDecorator` is not available for
`TaskScheduler`) the deprecated `ScheduledExecutorServiceWrapper` around a `ScheduledExecutorService`
bean was used instead; see its javadoc for details.

## Tenant ID

If your application is multitenant, you can stamp a tenant ID (for example, a UUID) onto the span.
It becomes a first-class searchable field, just like the user or the service name:

```java
try(LogSpan span = DLogContextHolder.newSpan("processOrder")){
        span.

setTenantId(tenantId); // Resolved, for example, from the request or from the JWT
// ... your code goes here
}
```

The tenant ID is handled exactly like the user: it is a plain MDC-stamped enrichment field, so
stamp it in each service where you resolve it (typically in the same place you stamp the user, for
example from the security context). Within one service, nested spans opened on the same thread keep
seeing the stamped value, and it is cleaned up when the span closes. DLog does not propagate the
tenant across service boundaries via headers: each service stamps its own. Values longer than 36
characters are trimmed server-side. On the server, the index page offers a "Tenant" filter and a
hideable "Tenant ID" column.

## Propagate Trace ID when calling other microservices via HTTP

### Option 1: Automatically when using RestTemplate

Add the interceptor first in the chain:

```java
@Bean
public RestTemplate restTemplate() {
    // ... your code to initialize yourRequestFactory

    List<ClientHttpRequestInterceptor> interceptors = new ArrayList<>();
    interceptors.add(new DLogTraceIdPropagatingInterceptor());
    InterceptingClientHttpRequestFactory interceptingRequestFactory =
            new InterceptingClientHttpRequestFactory(yourRequestFactory, interceptors);

    return new RestTemplate(interceptingRequestFactory);
}
```

### Option 2: Manually when using some other HTTP client

Include the following two headers:

* `X-DLog-TraceID`: the current trace ID, which you get from `DLogContextHolder.get().getTraceId()`.
* `X-DLog-ParentSpanID`: the current span ID (do not confuse it with the current parent span ID),
  which you get from `DLogContextHolder.get().getSpanId()`.

**Note:** A span has to be open at this point; otherwise `DLogContextHolder.get()` throws an
exception. `DLogContextHolder.getIfPresent()` and `DLogContextHolder.findTraceId()` return `null`
instead.
