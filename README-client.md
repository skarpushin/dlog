# Client Java Spring Applications

That is the application(s) that will send logs to DLog. This document walks through the one-time
integration of the `dlog-client` library into a Java Spring application, the client-side tunables,
and manual span/Trace ID handling. If you do not have a DLog server running yet, you can start one
locally with Docker - see [README-server.md](README-server.md). The project overview is in
[README.md](README.md).

## One-time configuration

### Step 1: Add Maven dependency:

```xml

<dependencies>
    <dependency>
        <groupId>com.github.skarpushin</groupId>
        <artifactId>dlog-client</artifactId>
        <version>1.1.0</version>
    </dependency>
</dependencies>
```

**NOTE**: You can check-out latest published version here: https://central.sonatype.com/artifact/com.github.skarpushin/dlog-client

### Step 1.1: Alternative: import the `dlog-bom` into `dependencyManagement`

Instead of pinning the version of every DLog artifact you depend on, you can import `dlog-bom` into the
`dependencyManagement` section - it aligns all DLog artifacts (`dlog-client`, `dlog-shared`) to a single
version:

```xml

<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>com.github.skarpushin</groupId>
            <artifactId>dlog-bom</artifactId>
            <version>1.1.0</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
```

and then declare dependencies without versions:

```xml

<dependencies>
    <dependency>
        <groupId>com.github.skarpushin</groupId>
        <artifactId>dlog-client</artifactId>
    </dependency>
</dependencies>
```

**NOTE**: The BOM manages only the DLog artifacts themselves. Versions of third-party libraries used by
`dlog-client` (like netty) still come from whatever manages your dependencies - see the section below if
you use `spring-boot-dependencies`.

### Step 1.2: When using `spring-boot-dependencies` in dependencyManagement

When using `spring-boot-dependencies` in dependencyManagement you might bump into jar hell
problem where pulled dependency versions are significantly older than needed. In that case you need to manually
add those dependencies to `dependencyManagement` section like this - see below.

Required versions:

* netty.version = `4.1.108.Final` (could be a bit lower, but not significantly)

```xml

<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-dependencies</artifactId>
            <version>2.0.4.RELEASE</version>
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

This filter will automatically initialize either new Trace or Nested Span based on HTTP request headers and populate
basic
insights like Action (HTTP method and URL) and IP address.

```java

@Bean
public FilterRegistrationBean<DLogServletFilter> dLogServletFilter() {
    return DLogConfigServletMethods.servletFilter();
}
```

### Step 3: Add LogEventSender and configure DLogAppender

**NOTE**: You might want to disable this configuration for local developers environment by default. I.e. you can add
profile `dlog` and use this to conditionally initialize beans

**NOTE 2**: Make sure to customize `MicroserviceExecutionInfo` bean initialization so it would provide actual
information. Below is an opinionated version based on `git-commit-id-plugin` maven git build plugin.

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
                null, // optional
                // \/ this works on Linux. For windows do System.getenv("COMPUTERNAME")
                System.getenv("HOSTNAME")
        );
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

    /** This bean allows you to keep an eye on pending messages queue size */
    @Bean
    @Profile("dlog")
    DLogAppenderHealthIndicator dLogAppenderHealthIndicator() {
        return new DLogAppenderHealthIndicator();
    }

    @Bean
    @Profile("!dlog")
    String disableDLog() {
        // NOTE: DLog must be explicitly disabled if it is not needed 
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

### Step 3.1. Adjust the way how version information is resolved

In the example above we use git information. In order for this information to be resolved, you can use maven build
plugin like this:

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

And then you need to make sure `git.properties` file will be loaded. Add this annotation to
your configuration file:

```java

@Configuration
@PropertySource(value = "classpath:/git.properties")
public class YourConfig {
    // ...
}
```

**NOTE**: If your build fails locally, just run `mvn git-commit-id:revision` -- that will generate missing
`git.properties` file.

### Step 4: Spring Security: Augment configuration to include User into Log insights:

Register `DLogUserToLogContextFilter` bean:

```java

@Bean
public DLogUserToLogContextFilter dLogUserToLogContextFilter() {
    return new DLogUserToLogContextFilter();
}

// This is needed to avoid registering this bean in servlet filter chain too
@Bean
public FilterRegistrationBean<DLogUserToLogContextFilter> dLogUserToLogContextFilterRegistration(
        DLogUserToLogContextFilter filter) {
    FilterRegistrationBean<DLogUserToLogContextFilter> ret = new FilterRegistrationBean<>();
    ret.setFilter(filter);
    ret.setEnabled(false);
    return ret;
}
```

Augment `HttpSecurity` configuration like this:

```java
addFilterAfter(dLogUserToLogContextFilter, SessionManagementFilter .class);
```

**IMPORTANT**: `dLogUserToLogContextFilter` must be **AFTER** SecurityContext is initialized.
So if you do some JWT authorization, put this filter after JWT authorization filter of your choice.

NOTE: You can provide your own implementation in case you want userId to be resolved differently.  

### Step 5: Augment Log4J2 logger configuration:

Add `packages` attribute to `Configuration` element:

```xml

<Configuration packages="org.dlog.client.appender.log4j2">
```

Define appender:

```xml

<Appenders>
    <DLogAppender name="dlog"/>
</Appenders>
```

Use this appender as any other appender:

```xml

<Root level="info">
    <!-- NOTE: We write only errors to Console as a default setting on Prod env -->
    <AppenderRef ref="Console" level="error"/>
    <AppenderRef ref="dlog"/>
</Root>
```

**NOTE**: For local development you might want to introduce alternative logging configuration
which will be more verbose when writing to console

### Step 5 (alternative): If your application uses Logback (Spring Boot's default)

Spring Boot applications log through Logback by default. In that case skip the Log4j2 configuration above
and declare the DLog appender in `logback.xml` instead:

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

The appender is instantiated by Logback during configuration initialization (earlier than Spring beans are
created), so it starts buffering events immediately and delivers them once the sender is wired. Inject the
dependencies with the Logback-specific helper (everything else - servlet filter, `MicroserviceExecutionInfo`,
trace propagation - stays exactly the same):

```java

@Bean
@Profile("dlog")
LogEventSender logEventSender(
        @Value("${dlog.server.host}") String host,
        @Value("${dlog.server.port}") int port,
        @Value("${dlog.server.user}") String user,
        @Value("${dlog.server.password}") String password,
        MicroserviceExecutionInfo microserviceExecutionInfo) {

    return DLogConfigLogbackMethods.buildNettySender(
            host, port, user, password, microserviceExecutionInfo);
}

/** This bean allows you to keep an eye on pending messages queue size */
@Bean
@Profile("dlog")
DLogAppenderHealthIndicator dLogAppenderHealthIndicator() {
    return new DLogAppenderHealthIndicator(DLogAppenderLogback.INSTANCE);
}

@Bean
@Profile("!dlog")
String disableDLog() {
    // NOTE: DLog must be explicitly disabled if it is not needed
    DLogAppenderLogback.INSTANCE.disable();
    return "ok";
}
```

**NOTE**: `DLogAppenderHealthIndicator` accepts either backend: call it without arguments for the Log4j2
`DLogAppender.INSTANCE`, or pass any appender implementing `LogEventBufferMetrics` (both appenders do).

## Client-side tunables

Client-side tunables (public fields of the `DLogAppender` (Log4j2) or `DLogAppenderLogback` (Logback)
appenders - both share the same async dispatch core and are wired as described in
[One-time configuration](#one-time-configuration)):

* `tooManyPendingMessagesThreshold` (`20000`) - when more events than this are pending dispatch,
  the oldest queued events are discarded. The appender never blocks the application thread.
* `sendBatchSize` (`256`) - events grouped into one sender submission.
* Sender retry pacing: `100` ms while the sender is temporarily not ready, `5` s after a failed
  submission.
* Netty sender bounds: at most `1024` outstanding writes with `32`/`128` KiB write-buffer
  watermarks, `5` s connect timeout, `10` s authentication response timeout, `10` s per-write
  timeout, heartbeat ping every `5` s with the channel considered unhealthy after `15` s without a
  pong, and reconnect backoff starting at `250` ms doubling up to `30` s.

## How to Define custom Span

During usual handling of requests you won't need to do this manually. But in cases when you spawn new threads or do some
other kinds of async-processing, you'll need to create new spans manually.

```java
try(LogSpan ignored = DLogContextHolder.newSpan("custom action name")){
        // ... your code goes here
        // try-with-resources needed so that span will be automatically closed and thread locals cleaned 
        }
// !!! WARNING !!! Span will be closed as soon as execution leaves `try` block, `catch` is NOT covered by the same span
```

When you receive correlation data from outside (e.g. `X-DLog-TraceID` / `X-DLog-ParentSpanID` headers of an incoming
request, or an event/message envelope), you can continue that trace by opening a nested span based only on the
received `traceId` and `parentSpanId`. The ID of the new span is generated automatically:

```java
try(LogSpan ignored = DLogContextHolder.nestedSpan(receivedTraceId, receivedParentSpanId, "custom action name")){
        // ... your code goes here
        }
```

## Tenant ID

If your application is multitenant, you can stamp a tenant id (for example, a UUID) onto the span - it
becomes a first-class searchable field, just like user or service name:

```java
try(LogSpan span = DLogContextHolder.newSpan("processOrder")){
        span.setTenantId(tenantId); // resolved e.g. from the request or JWT
        // ... your code goes here
        }
```

The tenant id is handled exactly like user: it is a plain MDC-stamped enrichment field, so stamp it
in each service where you resolve it (typically in the same place you stamp the user, e.g. from the
security context). Within one service, nested spans opened on the same thread keep seeing the stamped
value, and it is cleaned up when the span closes. DLog does not propagate the tenant across service
boundaries via headers - each service stamps its own. Values longer than 36 characters are trimmed
server-side. On the server, the index page offers a "Tenant" filter and a hideable "Tenant ID" column.

## Auto-creation of LogSpan for @Scheduled methods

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
        taskScheduler.setPoolSize(16); // tbd: adjust as needed
        taskScheduler.setThreadNamePrefix("sched-");
        taskScheduler.setTaskDecorator(new DLogTaskDecorator());
        return taskScheduler;
    }
}
```

**NOTE**: By default generated action names will be pretty long and sometimes not descriptive enough. So it is
recommended to adjust action name in the first line of your scheduled method like this:

```java

@Scheduled(fixedDelay = 2000)
public void yourScheduledMethod() {
    DLogContextHolder.get().setAction("Your background task name");
    // ...
}
```

**NOTE**: On Spring versions older than 6.2 (where `TaskDecorator` is not available for
`TaskScheduler`) the deprecated `ScheduledExecutorServiceWrapper` around a `ScheduledExecutorService`
bean was used instead - see its javadoc for details.

## Propagate Trace ID when calling other microservices via HTTP

### Option 1: _Automagically_ when using RestTemplate

Just add an interceptor (first in a chain) like this:

```java

@Bean
public RestTemplate restTemplate() {
    // ... your code to init yourRequestFactory

    List<ClientHttpRequestInterceptor> interceptors = new ArrayList<>();
    interceptors.add(new DLogTraceIdPropagatingInterceptor());
    InterceptingClientHttpRequestFactory interceptingRequestFactory =
            new InterceptingClientHttpRequestFactory(yourRequestFactory, interceptors);

    return new RestTemplate(interceptingRequestFactory);
}
```

### Option 2: Manually when using some other HTTP client

Make sure to include following 2 headers:

* `X-DLog-TraceID` put current TraceID that can be resolved by calling `DLogContextHolder.get().getTraceId()`
* `X-DLog-ParentSpanID` put current SpanID there (do NOT confuse with current ParentSpanID) that can be resolved by
  calling `DLogContextHolder.get().getSpanId()`

**NOTE**: Of course LogSpan supposed to be initialized by this point, otherwise you'll get an exception when calling
`DLogContextHolder.get()`  
