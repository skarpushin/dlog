# Distributed Logging

This project has a very simplistic and opinionated view on how distributed logging (and some level of observability) 
can be implemented in microservice-based software solution.

## Primary goals

* Provide Developer/Support team with a convenient way to find logs related to some particular incident or request
    * Use case 1: User sends screenshot with an error and you want to find logs related to that particular error
    * Use case 2: User complains about an error, but cannot provide any screenshots or messages for reference
    * Use case 3: Developers needs to investigate odd behavior regarding workflows that span multiple
      microservices/applications
* Must be
  * Just enough to troubleshoot intranet Business Applications 
  * Significantly cheaper than ELK, NewRelic, Grafana Loki and similar things in terms of Development and Operations
      * *as a trade-off: it doesn't have to be suitable for "Internet Scale" applications or have all possible "bells and whistles"*

## How it works

* Application ...
    * ... will read headers of incoming requests and inherit provided Trace ID if any
    * ... can define 1 or more nested Spans as needed for potential troubleshooting
    * ... sends logs to Distributed Log Server (asynchronously, custom Netty-based impl)
* In addition to usual information, each Log can be enriched with:
    * Action
    * User
    * IP
    * Service Name & Version
    * Node Name & IP
* DLog Web App processes this message queue and
    * Store simple logs index in the DB
    * Store logs contents on disk (compressed)
    * Provide Web UI for navigating logs and reading logs contents
  
## Platforms support

As of now it has facilities only for **Java + Spring** applications. 

Later on as (if) we add more platforms, we'll include similar things for them too.

# DLog Backend and WebUI installation / configuration

## Login profile

DLog Web App keeps authorization independent from the authentication provider. Activate exactly one
of the following Spring profiles when running the application:

* `login-database` - Spring Security form login backed by the DLog database. The database upgrade
  creates the standard `users` and `authorities` tables used by `JdbcUserDetailsManager`. Store
  passwords using the delegating password encoder format (for example, `{bcrypt}...`) and grant
  access by inserting `ROLE_ADMIN` into `authorities`.
* `login-oidc` - OAuth 2.0/OIDC browser login. Configure a client registration using Spring Boot's
  `spring.security.oauth2.client.registration` and `spring.security.oauth2.client.provider` properties.
  The login callback URL is `/login/oauth2/code/{registrationId}`. Claims named `groups`,
  `cognito:groups`, or `roles` containing `ADMIN` or `ROLE_ADMIN` are mapped to `ROLE_ADMIN`.

For example, an OIDC deployment can be started with:

```text
--spring.profiles.active=secrets,login-oidc
```

and configured with:

```yaml
spring:
  security:
    oauth2:
      client:
        registration:
          cognito:
            provider: cognito
            client-id: ${DLOG_OIDC_CLIENT_ID}
            client-secret: ${DLOG_OIDC_CLIENT_SECRET}
            authorization-grant-type: authorization_code
            scope: openid,profile,email
        provider:
          cognito:
            issuer-uri: https://cognito-idp.example/your-user-pool
```

Do not activate both login profiles. The application fails during security-chain construction if
more than one login configuration is active.

## Database profile

The database schema is managed by Liquibase. Migrations are stored in
`dlog-webapp/src/main/resources/db/changelog/db.changelog-master.yaml` and are applied automatically
when the application starts. Do not copy the old SQL files into the database container: the
application, rather than the database image, owns schema upgrades.

Configure the database with the normal Spring Boot datasource properties. The JDBC URL selects the
database used by Liquibase; the application includes MariaDB and PostgreSQL JDBC drivers. Activate
the matching data-access profile as well:

* `db-mariadb` - MariaDB/MySQL-compatible EasyCrud SQL dialect.
* `db-postgresql` - PostgreSQL EasyCrud SQL dialect.

For example, a PostgreSQL deployment can use:

```properties
spring.profiles.active=db-postgresql,login-oidc
spring.datasource.url=jdbc:postgresql://db.example/dlog
spring.datasource.username=dlog
spring.datasource.password=${DLOG_DB_PASSWORD}
spring.liquibase.change-log=classpath:/db/changelog/db.changelog-master.yaml
```

For a fresh installation, create an empty database and grant the application user permission to
create tables, indexes, constraints, and Liquibase's `DATABASECHANGELOG` tables. The initial
changelog creates the complete schema and all indexes and constraints, when the application starts. 
If a database contains an earlier development schema, recreate it as an empty database before 
starting this version; this changelog does not provide migrations from those schemas.

Liquibase supports additional database engines when their JDBC driver is supplied. Engines other
than MariaDB and PostgreSQL also need a matching EasyCrud SQL dialect profile if they require
database-specific query syntax.

# Client Java Spring Applications
The one that will send logs to DLog.

## One-time configuration

### Step 1: Add Maven dependency:

```xml
<dependencies>
  <dependency>
      <groupId>org.dlog</groupId>
      <artifactId>dlog-client</artifactId>
      <version>0.6.3</version>
  </dependency>
</dependencies>
```

**NOTE**: You can check-out latest published version here **TBD**   

### Step 1.1: When using `spring-boot-dependencies` in dependencyManagement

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

This filter will automatically initialize either new Trace or Nested Span based on request headers and populate basic
insights like Action and IP address.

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
In the example above we use git information. In order for this information to be resolved, you can use maven build plugin like this:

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
            ${project.build.outputDirectory}/git.properties</generateGitPropertiesFilename>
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

**NOTE**: If your build fails locally, just run `mvn git-commit-id:revision`  


### Step 4: (Spring Security) Augment configuration to include User into Log insights:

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
So if you do some JWT authorization, put this filter after JWT authorization filter of your choice

### Step 5: Augment Log4J2 logger configuration:

Make sure `packages` attribute is added to `Configuration` element:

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

## How to Define custom Span

During usual handling of requests you won't need to do this manually. But in cases when you spawn new threads or do some other kinds of async-processing, you'll need to create new spans manually. 

```java
try (LogSpan ignored = DLogContextHolder.newSpan("custom action name")) {
  // ... your code goes here
  // try-with-resources needed so that span will be automatically closed and thread locals cleaned 
}
// !!! WARNING !!! Do not add `catch` clause as by the time execution reaches it, span will be 
// closed and whatever you log in such catch clause will not be logged as a part of your span.
```

## Auto-creation of LogSpan for @Scheduled methods
If your application uses `@EnableScheduling`, make sure to wrap executions to automatically create LogSpans.
You need to define `ScheduledExecutorService` bean like this:

```java
@Configuration
@EnableScheduling
public class SchedulerConfig {
  @Bean
  ScheduledExecutorService scheduledExecutorService() {
    return new ScheduledExecutorServiceWrapper(
            Executors.newScheduledThreadPool(16 /*tbd: adjust as needed*/), 
            new WrapperFactoryDLogImpl());
  }
}
```

**NOTE**: By default generated action names will be pretty long. So it is recommended to adjust action 
name in the first line of your scheduled method like this:
```java
@Scheduled(fixedDelay = 2000)
public void yourScheduledMethod() {
  DLogContextHolder.get().setAction("Your background task name");
  // ...
}
```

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
* `X-DLog-ParentSpanID` put current SpanID there (do NOT confuse with current ParentSpanID) that can be resolved by calling `DLogContextHolder.get().getSpanId()`

**NOTE**: Of course LogSpan supposed to be initialize by this point, otherwise you'll get an exception when calling `DLogContextHolder.get()`  
