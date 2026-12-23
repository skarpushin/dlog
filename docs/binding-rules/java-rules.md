# Java-code rules

## Basics

* Do not use reflection to get or set properties values, or to invoke methods.
* Do not use these features of java language:
    * `var`: Use explicit types instead,
    * `record`: use regular POJOs instead with getters and setters.
* Avoid using `default`: methods implementations in interfaces
* Packages are created and classes are located per feature area, so i.e. `login` functionality must be clubbed together
  under package `login` (controllers, services, other beans)
* Do not write code that has too much nesting (define separate methods/classes and call them) instead of just keep
  adding nesting. Avoid nesting levels for both types of brackets exceed 3.

## General

* Whenever Exception (Throwable) is caught, it must be either wrapped and thrown with new exception or be logged with
  full
  cause chain. Logging preferred to be performed at the topmost "facade" layer (usually in ControllerAdvice) or topmost
  code block of the background workers/handlers (i.e. `@Scheduled` methods or queue event handlers)
* When there is some field that might have one value which belong to a fixed set of values defined in the source code,
  use Enums instead of String constants, unless there is a very strong reason not to do so which must be explained in
  the javadoc
* Unless explicitly required and specified, no circuit braking logic (return nulls/stubs, retry, retry with a backoff,
  etc...) must be implemented; so if Method fails to perform a job because some storage or transfer media (DB, Redis,
  RabbitMQ, etc...) is unreachable exception must be thrown

## Javadoc

* If Method's code is easy to read like normal English sentences, javadoc might not be needed at all for this
  Method; strive for the code itself (identifier names) to be its documentation, rather than writing javadoc to explain
  code that is hard to read
  and perceive.
* The same explanation is written in one place only. When several classes take part in the same process or
  relationship, javadoc goes to the major one (the container or coordinator), ; the javadoc of the other classes only
  refers to that place using `see` tag.
* Explanation related to some method must be placed on that method, not on interface/class.
* Interface/class javadoc might contain only overall description of what this thing is for and workflow-related
  comments.
* No need to explain why something is NOT done.
* When writing javadoc, image yourself an English teacher who writes only proper English sentences. Javadoc should be
  written in the present tense, specifically using the third-person indicative (declarative) mood
  rather than the imperative mood.
* Write a crisp summary sentence, make it a standalone, third-person description ending with a period (e.g.,
  "Calculates the total tax". instead of "This method calculates...").
* Document the contract, not the internals. Specify preconditions, postconditions, thread-safety guarantees, and side
  effects. Leave implementation details to inline comments.
* Be explicit about nullability and collections. State whether parameters can be null, what happens if null is passed,
  whether the method ever returns null (or an empty collection/Optional), and what elements returned collections
  contain.
* Skip redundant comments. Omit Javadoc on trivial getters/setters or overridden methods that do not alter the
  superclass contract. Use {@inheritDoc} when extending existing documentation. Create javadoc only when identifier
  names are not self-descriptive. Avoid javadoc that says obvious things like "Put
  name in the name field".

## Code Design Principles

* Single Responsibility Principle: a class has one reason to change. A concern (one piece of knowledge) that changes on
  its own (when a requirement could change it without touching the class that uses it) is an
  interface of its own, injected.
* Open/Closed Principle: a new kind of behaviour is a new implementation registered in a configuration class,
  never a new branch in, or a subclass of, the code that already works.
* Liskov Substitution Principle: every implementation keeps the contract of its interface, so that any one can
  take the place of another. Where a subclass could not, delegate instead of extending.
* Interface Segregation Principle: a consumer depends on the smallest interface that carries what it uses.
* Dependency Inversion Principle: fields and parameters are interfaces; code that uses an object never creates
  it.
* DRY: a piece of domain knowledge lives in one place, under a clear name, where it is looked for. Looking alike is not
  duplicating.
* SLAP: the statements of a method stay at one level of abstraction; a step of a lower level becomes a method
  of its own.

## Utility classes

* Do not use interfaces like utility classes. Create final class with private constructor instead
* When some logic is considered to be extracted to the utility class make a distinction:
    * If that logic can operate without any external dependencies and unlikely be needed to be mocked during unit-tests,
      than it is most likely fine to reside in a utility class
    * But if that logic depends on some external dependencies and is likely to be needed to be mocked during unit-tests,
      than it is better to extract it into a separate bean and used appropriately
* Whenever some template (i.e. Thymeleaf) needs some formatting logic, do not place it into POJOs, create separate
  utility classes instead and make template invoke those utility methods.

## Layers separation

### Facade layer

* Row classes into Dto translation must be performed at the facade layer.
* Do not create DTO classes if Row class can be transmitted to the front-end. Bad practice is to define DTO POJO which
  basically mimics Row POJO.
* Consider creating dedicated DTO only if narrow subset of fields must be transmitted (due to performance or
  security reasons), otherwise transmit Row classes themselves
* When UI requires data from multiple linked tables consider creating aggregation DTO which has list of items that
  needed to be rendered and then map of referenced entities, i.e. for the list of DocumentRow you need to render also
  authors of those documents, in such case `DocumentsListDto` can be defined with the `List<DocumentRow> items` field
  and `Map<Long, UserRow> users`

### REST API conventions

#### Entity Yyy

* URL paths for CRUD of Yyy entity must be `/api/yyy`
* Create Yyy entity must be performed via POST `/api/yyy` must accept YyyRequest POJO and return YyyRow (unless there is
  strong reason to define DTO)
* Read Yyy entity must be performed via GET `/api/yyy/{id}`
* Update Yyy entity must be performed via PUT `/api/yyy/{id}`
* Delete Yyy entity must be performed via DELETE `/api/yyy/{id}`

#### Entity Zzz which is "child" of Yyy

* Create Zzz: must be performed via POST `/api/yyy/{yyyId}/zzz` must accept ZzzRequest (which do not have yyyId)
* Read Zzz: must be performed via GET `/api/zzz/{zzzId}` and return ZzzRow
* Update Zzz: must be performed via PUT `/api/zzz/{zzzId}` must accept ZzzRequest and return ZzzRow
* Delete Zzz: must be performed via DELETE `/api/zzz/{zzzId}`

#### Related entities

* If logical entity consists of several rows and their change must happen atomically / coordinated, then REST API can
  accept DTO which contains change requests to multiple rows. Service layer implementation then is responsibility for
  reconciling current state with a requested one (do not just delete all and add new: reconcile -- add new, delete
  missing, update existing)

### Service layer

* Transactions must be performed at the service layer (add annotation on methods implementation).
* Prefer to implement permissions checks in the Row Auth classes (i.e. permissions checks to SomeEntityRow must be
  implemented either in the extension of EasyCrudAuthorizationPerRow<SomeEntityRow> class for per-row access control, or
  in the extension of EasyCrudAuthorizationPerTable for table-wide permissions control).
* Whenever backend needs to access data on its own (there is no HTTP request context or other context where we have
  authenticated user), SecurityContext must be used to perform such access. Use instance of `ElevationRunner` (ideally
  one per logical
  domain) that elevates to the surrogate user with proper rights (usually quite wide), i.e. `Roles.SYSTEM`

#### Validation

* Whenever we implement Create or Update operations we must prefer validation of the Row rather than Request.
  Request-based validations must be done ONLY when it is not possible to map data from Request POJO into Row instance
  without performing validation.
* Do not use Jakarta validations and `@Valid`; validations must be performed using Summerb's validation approach in
  RowValidation classes
* When implementing RowValidation class, prefer to use `ctx` methods for validation. use explicit `ValidationError`
  addition only if there is no equivalent in `ValidationContext`
* If field is required, then use existing `ctx.hasText()`, `ctx.notNull()` or `ctx.notEmpty()` validations or their
  message codes, do not introduce new message codes
* Validation error code and its translation must be about 1 field, do not attempt to explain workflow or relationship
  between multiple fields in validation error

## Conventions

* findXXX method might return null, neve exception, whilst getXXX method will either return result or throw exception if
  result cannot be retrieved

## EasyCrud usage

* When using rowService for looking for data and we want to throw exception if row not found, just use getXXX method
  instead of findXXX method.

## Spring beans

* When creating beans, create separate interface and implementation class for that bean. Bean must be explicitly
  registered in the relevant `@Configuration` class, do not use annotations on classes.
* Beans configuration must reside in the configuration package of the appropriate module.
* Configuration classes must club together beans by aspect: Web requests processing in one, Security in other, generic
  data access in 3rd, Service beans in forth and so on... Distinctive big areas of functionality might have own
  configuration classes (i.e. Client API for some external service might be defined in its of own configuration file),
  this is especially true if we need to turn off or replace with stubs during integration testing.

## POJOs (data transfer objects, domain data classes, etc...)

* Do NOT create "withers" for setting POJO properties, like `withXXX(...)`. Use regular void setters instead.
* Avoid constructor initialization (or static initializers like `of(...)`) for POJOs, use setters instead.
* DTOs (including outgoing ones) must be regular POJOs with getters and setters and empty constructor. If an attacker
  will be capable to call setters, it means that system is already compromised. Also, client code (which at some point
  might be java) will need to deserialize those DTOs.

## Naming

* If sole purpose of the POJO is to be a data transfer object (to pass data between services boundaries
  backend-frontend, consumer-backend, etc.. via REST API, message queue, etc...) it must be suffixed with `Dto`.
* For create and update operations define `Request` POJOs, i.e. for YyyRow create and update operations define
  `YyyRequest` POJO. ID
  must not be a part of this class.
* If there is a need to create DTO for list of `YyyRow`, then name should be `YyyListDto`
* Class that performs translation from Row into Dto must be suffixed as `Translator`
* Translator methods should be named as `to` and then name of the class they translate to, so if return type is
  `UserDto` then translation method must be called `toUserDto`
* Do not call methods with generic words which are not descriptive, like `handle`, `handleSomePojo`,
  `process`, `processSomePojo`, `check`, etc...:
    * Method name must enable quick understanding of what the method does.
    * In cases when method logic is too hard to explain in few words, then consider splitting the method into smaller
      ones with clear intent, subject and result.
    * As a fallback, javadoc can be written to explain such method logic, but that must be last resort
* When creation methods like `find` and `get` and arguments list is not very long, list them in the method name, like
  `findUserById` or `getUserById`

## Tests

* When creating integration tests, all calls to MockMvc must be encapsulated in MvcActions class.
* Create unit tests ONLY when test subject is a small piece of code which can be easily tested without too much (2 mocks
  are fine) mocking, otherwise prefer integration or end-to-end tests with real dependencies being injected.
* When creating unit tests, treat units under test as black boxes as much as possible - verify method invocation
  results.
* When creating any tests stick to the GIVEN-WHEN-THEN scheme.
* Run tests and ensure they pass before claiming that task is completed. Fix code or tests as needed.
* Do NOT run tests if they are marked as `@Disabled` or located in a class that is marked as `@Disabled`. I repeat:
  NEVER run disabled tests.

## Consuming REST API

* For the consumption of REST API we must use Spring's RestTemplate
* Tokens/api-keys must be set via interceptors