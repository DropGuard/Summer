# Summer Framework

[![Build Status](https://img.shields.io/github/actions/workflow/status/DropGuard/Summer/maven.yml)](https://github.com/DropGuard/Summer/actions/workflows/maven.yml)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.dropguard/summer-parent.svg?color=blue)](https://central.sonatype.com/artifact/io.github.dropguard/summer-parent)
[![Java](https://img.shields.io/badge/Java-25+-blue.svg)](https://github.com/DropGuard/Summer)
[![License](https://img.shields.io/badge/License-MIT-green.svg)](https://github.com/DropGuard/Summer/blob/main/LICENSE)

> A minimalist JDK-native framework for building CRUD APIs.

Summer is a clarity-first reconstruction of the minimal runtime model behind CRUD services.

> The essential mechanics behind most CRUD-oriented services do not require thousands of classes, deep inheritance hierarchies, or complex startup lifecycles.

* * *

## Quick Start

### 1. Install the CLI

Summer projects are best managed using the official `summer` single-binary CLI:

```bash
# macOS / Linux
curl -fsSL https://raw.githubusercontent.com/DropGuard/summer-cli/main/scripts/install.sh | bash

# Windows (PowerShell)
irm https://raw.githubusercontent.com/DropGuard/summer-cli/main/scripts/install.ps1 | iex
```

### 2. Scaffold & Run

Generate and start a new project in seconds:

```bash
# Generate project (wires summer-build-parent & starter-web)
summer create myapp --group-id com.example

# Start hot-reload dev server on :8080
cd myapp
summer dev
```

### 3. The Everyday Workflow

| Step | CLI Command | Pure Maven Alternative | What it does |
|---|---|---|---|
| **1. Scaffold** | `summer create myapp` | (See manual POM below) | Scaffolds a new project with AOT, Jandex, and ArchUnit guardrails |
| **2. Develop** | `summer dev` | `mvn summer:dev`<br>(needs `io.github.dropguard` in your pluginGroups, or use `mvn io.github.dropguard:summer-maven-plugin:dev`) | Hot-reload dev loop on `:8080` (TCP proxy + eager-kill & lazy-reboot) |
| **3. Test** | — | `mvn test` | Runs application tests |
| **4. Ship** | `summer build` | `mvn package` | Generates AOT constructor wiring → runnable fat jar (`java -jar`) |

---

### Manual Maven Setup (Optional)

If you prefer configuring Maven manually without the CLI, inherit `summer-build-parent` and add `summer-boot-starter-web`:

```xml
<parent>
    <groupId>io.github.dropguard</groupId>
    <artifactId>summer-build-parent</artifactId>
    <version>${summer.version}</version>
</parent>

<dependencies>
    <dependency>
        <groupId>io.github.dropguard</groupId>
        <artifactId>summer-boot-starter-web</artifactId>
    </dependency>
</dependencies>
```

> **Tip:** Inheriting `summer-build-parent` automatically configures Jandex indexing, BOM dependency versions, and the build-time AOT plugin (`generate-aot` bound to `process-classes`). Projects scaffolded via `summer create` also include pre-configured ArchUnit guardrails (e.g., catching AOP self-invocation traps) out of the box. See [**A Minimal Example**](#a-minimal-example) below for sample code.

* * *

## A Minimal Example

Here is what Summer looks like in practice. Notice the strict constructor injection and the explicit `Request` object parsing.

> **Note:** `@Component` classes must have exactly one public constructor.

```java
// 1. Repository
@Component
public class UserRepository {
    public User findById(String id) {
        // DB Access
        return new User(id, "Alice");
    }

    public User save(User user) {
        // DB Insert
        return user;
    }
}

// 2. Service
public interface UserService {
    User getUser(String id);
    User createUser(User user);
}

@Component
public class UserServiceImpl implements UserService {
    
    private final UserRepository repository;

    public UserServiceImpl(UserRepository repository) {
        this.repository = repository;
    }
    
    @Override
    public User getUser(String id) {
        return repository.findById(id);
    }

    @Transactional
    @Override
    public User createUser(User user) {
        return repository.save(user);
    }
}

// 3. Controller — Gin-style: write to the context, return void
@RestController("/users")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @Get("/{id}")
    public void getUser(HttpContext ctx, @PathParam("id") String id) {
        // Zero-reflection parameter binding
        ctx.json(HttpStatus.OK, userService.getUser(id));
    }

    @Post("")
    public void createUser(HttpContext ctx) {
        // Automatic JSON body binding & validation
        User user = ctx.validatedBody(User.class);
        ctx.json(HttpStatus.CREATED, userService.createUser(user));
    }
}

// 4. Global Exception Handling
@Component
public class GlobalErrorHandler {
    @ExceptionHandler(UserNotFoundException.class)
    public void handleNotFound(UserNotFoundException e, HttpContext ctx) {
        ctx.json(HttpStatus.NOT_FOUND, new ErrorResponse("Not Found", e.getMessage()));
    }
}
```

The demos live in this repository but are deliberately **not** reactor modules — a framework
must never depend on its own showcases, so the full reactor build never compiles or tests
them. CI covers them in a dedicated step (`mvn -f samples/pom.xml verify`), and the local
equivalent — after installing the current snapshot with `mvn install -DskipTests` — is
`make samples-verify`. Run it whenever a change touches the public API surface, the Maven
plugin, or the Netty server: the samples are the only code exercised from the "user
project" position, so a contract change that passes the TCK but breaks a full-stack demo
surfaces here.

For a fully working, runnable sample—featuring domain models, nested repositories, and database transaction management—run one of the demo applications bundled within this repository (`summer-twitter` showcase, `summer-realworld`, or `summer-issue-tracker`):

```bash
# Samples are not reactor modules: install the framework snapshot into the
# local repository first (the demos resolve it exactly like user projects do).
mvn install -DskipTests
make run SAMPLE=summer-twitter   # also: summer-realworld, summer-issue-tracker
```

* * *

## Performance Benchmarking

Summer is built for extreme high-concurrency throughput. The benchmark suite pits Summer against Spring Boot 3 (Tomcat Virtual Threads), Gin (Go), and Fastify (Node.js) in a pure in-memory JSON CRUD battle running inside isolated Docker containers (2 CPU Cores / 512MB RAM, physical core pinning with server on cores 0,1 and k6 on cores 2,3,4,5).

### Micro-Benchmark Results (2 CPU / 512MB RAM)

| Metric | Spring Boot (Java / Jackson) | Summer (Java / Jackson) | Summer (Java / Avaje) | Gin (Go / Stdlib) | Fastify (Node.js / V8) |
|---|---|---|---|---|---|
| **Requests/sec (RPS)** | 33,640.66 | **52,242.69** | **52,465.47** | 40,670.69 | 38,069.28 |
| **Avg Latency (ms)** | 2.90 | **1.86** | **1.85** | 2.39 | 2.55 |
| **P50 Latency (ms)** | 2.33 | **1.31** | **1.30** | 1.59 | 1.93 |
| **P95 Latency (ms)** | 6.45 | **5.34** | **5.25** | 7.12 | 6.67 |
| **P99 Latency (ms)** | 10.61 | **9.40** | **9.59** | 11.82 | 11.39 |

> See [**summer-benchmark**](summer-benchmark/README.md) for full methodology, client GC mitigation details, and reproduction steps.

* * *

## Dual DI Engine

Summer is a Java web framework with two interchangeable DI engines: reflection-based
runtime wiring and compile-time code generation. **AOT is the production engine** — the
`summer-maven-plugin` generates the wiring at build time, so startup is direct
constructor calls with no reflection. **Runtime is the test engine** — it scans Jandex
indexes at startup and is the default during development. Dev mode is an escape hatch
for debugging: pin either engine explicitly with `-Dsummer.engine`.

| | Runtime Engine | AOT Engine |
|---|---|---|
| **Wiring** | Reflection at startup (Jandex index scan) | Compile-time code generation |
| **Role** | Test engine (development default) | Production engine (build-time default) |
| **Startup cost** | ~200ms (classpath scanning) | ~10ms (direct constructor calls) |
| **Failure point** | `NoSuchBeanException` at runtime | Compilation error (fail-fast) |

Both engines share the same annotation contract (`@Component`, `@Configuration`, `@Bean`, `@ConditionalOnBean`, `@ConfigMapping`). Switching requires no code changes: `application.yml` defaults to `runtime` for development, and the Maven plugin rewrites it to `aot` at build time — so production builds run AOT.

**Engine classpath constraint** (Quarkus-aligned): the AOT engine is wired at build time and needs no index at runtime — it is the fat-jar engine. The Runtime engine scans `META-INF/jandex.idx` at startup, so it belongs on the exploded classpath (dev mode, tests) where every jar carries its own index; a shaded fat jar collapses the index files and is AOT-only. Pin the engine with `-Dsummer.engine` / `SUMMER_ENGINE` (precedence: system property > environment variable > `application.yml` > default).

```yaml
# application.yml — development default; the Maven plugin flips it to aot at build time
summer:
  engine: runtime
```

```java
// Single entry point; engine resolved from configuration.
SummerApplication.run(args);
```

* * *

### How `@ConditionalOnBean`, `@Replaces` and `@Mock` Compose

Three layers, applied in order. Learn the order and you don't need to memorise how each pair combines.

| Layer | Decides | Applies in |
|---|---|---|
| `@ConditionalOnBean(X)` | whether a candidate is present at all (cascading: if X is withdrawn, so is its dependent) | production and tests |
| `@Replaces(X)` | which present candidate holds X's position. It means "if X stands, I take its place", not "X must exist" | production and tests |
| `@Mock X` | which instance holds X's position. The two rows above are computed first, without mocks, exactly as in production; the mock then takes over whatever holds X's position | tests only |

What follows from the order:

- A mock never decides which beans exist, only which instance holds a position. Conditions see the real beans, so a test has the same layout as production.
- If X was withdrawn by a condition, `@Replaces(X)` is not an error and the replacer simply stands. Add `@ConditionalOnBean(X)` to the replacer if it should follow X instead. A target that was never discovered (a typo, a missing module) still fails with `@Replaces target not found`.
- Two candidates that survive conditions cannot both replace the same present target: assembly fails with `AmbiguousBeanException`, even when that target is mocked. Linear replacement chains are allowed.
- Mocking either end of a `@Replaces` chain withdraws the whole chain, class-level and method-level alike, so only the mock remains.
- Mocking a type that production withdraws (its condition fails) fails the build: there is no bean for the mock to stand in for. Satisfy the condition in the test, or drop the mock. A conditional cycle fails the same way, whether or not one side is mocked.

You can always see what was withdrawn. Startup logs one info line listing every candidate that was withdrawn and why. A `NoSuchBeanException` for a type that was discovered and then withdrawn names the withdrawn candidate and the reason, for example `withdrawn during assembly: com.acme.FeatureGated (@ConditionalOnBean(com.acme.Feature) not satisfied)`.

Mocking a type that was never discovered is legal: narrow tests mock collaborators instead of listing them, so the mock is that type's only source and conditions on it pass. That logs at debug. In a whole-classpath test it warns, because it usually means a stale mock.

## The Execution Pipeline

Summer is built around one core idea:

> Web request processing and method invocation are modeled as explicitly visible execution chains.

**HTTP Execution:**
```text
HttpServer → MiddlewareChain → Router → Handler
```

**Service Method Execution:**
```text
Proxy → InterceptorChain → Target Method
```

Instead of relying on deep container magic, there is no hidden execution layer beyond this model. Summer keeps execution explicit and predictable.

Cross-cutting concerns (AOP proxy chain, @Transactional) intercept every layer above
the IoC container — they are interceptors, not layers.

* * *

## Philosophy & Design Principles

**Explicit Execution Over Implicit Magic.**

Summer intentionally enforces strict architectural constraints. If something requires implicit behavior to work, it likely does not belong in Summer:

1. **Clarity over convenience.** (No hidden initialization phases).
2. **Constructor injection only.** Fail-fast on ambiguity. No circular dependency resolution.
3. **Interface-first AOP (JDK dynamic proxy).** No subclass-based proxying (CGLIB).
4. **Stateless by default, Context by necessity.** All components (`@Component`) are instantiated as singletons. Request state flows explicitly as method arguments (`HttpContext`). However, for cross-cutting infrastructural state like Database Transactions, Summer leverages the `ScopedValue` API running on ephemeral Virtual Threads to prevent method signature pollution without the memory leak risks of `ThreadLocal`.
5. **Composition over Inheritance.** Small interfaces are preferred over abstract base classes. Summer avoids deep inheritance hierarchies.
6. **Minimal feature surface.** Summer core is intentionally minimal and does not bundle validation or security. Validation is provided via optional modules.
7. **Code as Configuration / Code as Documentation.** Summer avoids externalizing every possible tweak into YAML or JSON. Moving all runtime logic into configuration files fragments the application's intent and makes it harder to trace. Instead, Summer encourages utilizing fluent builders and explicit code to configure server parameters (like timeouts). This keeps logic cohesive and ensures that the configuration is as readable and version-controlled as the rest of the application.
8. **JDK 25 baseline.**

### The Hypothesis (What Summer Tries to Prove)

For a typical CRUD application, the core runtime model can be reduced to:

1. Constructor-based dependency injection
2. A small HTTP routing layer
3. Interface-based method interception
4. A minimal transaction boundary (REQUIRED only)
5. Explicit middleware execution

No automatic configuration layers. No subclass-based proxying. No complex `BeanPostProcessor` / `InitializingBean` lifecycle hook mazes. No classpath-driven magic.

* * *

## Supported Features

*   Singleton IoC container
*   Constructor injection (records seamlessly supported)
*   `@Configuration` + `@Bean` (framework-standard bean registration)
*   `@ConfigMapping` + `@WithDefault` (type-safe YAML config binding to interfaces)
*   `@ConditionalOnBean` / `@Replaces` (declarative conditional assembly)
*   Interface-based AOP
*   `@Transactional` (single datasource, REQUIRED only)
*   Middleware-based HTTP handling (with explicit Annotation Routing)
*   Basic annotation routing (`@RestController`, `@Get`, `@Post`, `@Put`, `@Delete`)
*   JSON request/response binding + built-in validation (`ctx.validatedBody`, Jakarta Validation + avaje-validator)
*   YAML configuration (`application.yml`, `${VAR}` / `${VAR:-default}` placeholders)
*   JDBC template with `@RowModel` (record-based row mapping)
*   Redis client (`summer-data-redis` + starter)
*   gRPC client & server
*   WebSocket support
*   Virtual thread-based HTTP request handling (Project Loom)
*   Global exception middleware
*   Server-Sent Events (`SseStream` / SSE) & HTTP Chunked responses (`ChunkedResponse`)
*   Prometheus-compatible metrics (`MetricsMiddleware`, `summer-web-middleware`)
*   Lifecycle: `@PreDestroy` (runs on the raw instance, before `AutoCloseable.close()`, in reverse
    creation order). Initialization needs no annotation — constructor injection makes the
    constructor the fully-wired point; post-startup work uses `ApplicationRunner`.

* * *

## Intentionally Unsupported (Non-Goals)

Summer is an experiment in reduction — not expansion. If a feature is not listed in the **Supported Features** section, it is intentionally unsupported.

*   Field injection (`@Inject`, `@Autowired`, `@Value`) & Setter injection (use constructor injection exclusively)
*   Circular dependency resolution
*   Class-based proxying (CGLIB)
*   Prototype scope (Singleton only)
*   Multi-threaded application startup (context initialization is single-threaded by design)
*   Distributed/XA transactions
*   Nested transactions (REQUIRED only — a `@Transactional` call inside an active transaction
    fails loudly with `SummerTransactionException`)
*   Cross-thread transaction propagation (a `@Transactional` boundary is bound via `ScopedValue`
    on its own virtual thread; work dispatched to another thread is intentionally OUTSIDE the
    transaction — it gets its own auto-commit connection and its writes survive a rollback.
    Keep transactional data access on one thread)
*   Classpath-based guessing (e.g., "if DataSource is on classpath, auto-configure JdbcTemplate"). Explicit engine selection with `@ConditionalOnBean` is supported — components may follow the active engine via marker beans.
*   Bean post-processor ecosystem & complex lifecycle hooks
*   Security module
*   Built-in thread pool / executor service (use virtual threads or bring your own)
*   Framework-level custom ClassLoader Hot-Reload (rely on JVM hotswap instead)
*   Ecosystem compatibility (Spring Data, Actuator, Starters, etc.)
*   HTTP `HEAD` routing (no `@Head`, no HEAD→GET fallback): a HEAD request to any route answers
    404 — correct HTTP, and the RESTful methods Summer serves are all GET-shaped anyway. Uptime
    monitors and link checkers that prefer HEAD fall back to GET on their own; point them at GET.

* * *

## Observability & Metrics

Summer provides a lightweight observability suite through the `MetricsRegistry` and `MetricsMiddleware`. It tracks concurrent requests, total throughput, error counts, and system uptime.

To enable observability, simply register the `MetricsMiddleware` in your application context. The metrics are exported in plain-text format compatible with **Prometheus**.

**Example: Exposing Metrics via Controller**
```java
@RestController("/_system")
public class SystemController {
    private final MetricsRegistry registry;

    public SystemController(MetricsRegistry registry) {
        this.registry = registry;
    }

    @Get("/metrics")
    public void metrics(HttpContext ctx) {
        ctx.setHeader("Content-Type", "text/plain; version=0.0.4");
        ctx.text(HttpStatus.OK, registry.scrape());
    }
}
```

Once exposed, you can point your Prometheus instance to `/metrics` to begin scraping.

* * *

## Threading Model: Virtual Threads, No Built-in Pool

Summer's HTTP server dispatches every incoming request on a **virtual thread** (`Thread.startVirtualThread`). Virtual threads are lightweight, JVM-managed threads that can handle millions of concurrent connections with minimal memory overhead.

Summer **does not** provide a built-in thread pool or `ExecutorService`. This is intentional:

*   The framework handles HTTP dispatch; **you** handle your own concurrency.
*   If your business logic requires a thread pool, create one explicitly in your service layer.
*   This avoids framework-managed threading magic and keeps concurrency decisions visible in your code.

```java
// You're free to use any concurrency model in your own code:
ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
pool.submit(() -> myBlockingIoTask());
```

> **THREAD SAFETY WARNING**
>
> `HttpContext` and `Request` are **not thread-safe**. Since Summer dispatches each request on an isolated virtual thread, internal state is safely confined to the call stack. 
> 
> If you initiate a background task (e.g., using an ExecutorService), you **must not** pass the `HttpContext` or `Request` object directly to the other thread. Instead, extract the required data (strings, parsed objects, etc.) and pass only those. This mirrors the design of frameworks like Gin.

### WebSocket Threading and Backpressure

WebSocket user code follows the same rule as HTTP: it **never runs on the event loop**. Each connection gets one serialized virtual thread that runs the registration callback first, then delivers every inbound message through your `onMessage` handler (and WebSocket interceptors) on that same thread. Blocking inside a WebSocket handler is safe — it stalls only that one connection, never other WebSocket connections or HTTP traffic.

Inbound messages are buffered per connection (up to `server.ws-message-queue-capacity`, default 64). When the buffer fills because a handler is slow, the server suspends reads on that connection, which turns the slowness into TCP backpressure — a well-behaved client simply slows down. Frames that were already decoded inside the read batch under way are buffered too (bounded by the batch) and delivered in order once the handler catches up — a backpressured peer is never closed for arriving in a batch, and there is no overflow close: TCP cannot deliver what the server does not read. One edge is handled loudly rather than silently:

*   **An exception from a message handler or interceptor** closes the connection; `onClose` still fires.

`onClose` is queued like a message: it fires after every buffered message has been delivered, on the connection's virtual thread.

### Outbound Backpressure: Blocking Writes and the Stall Watchdog

The same rule applies on the way out. `WebSocketContext.send()` and chunked/SSE `ChunkedResponse.write()` **block the calling virtual thread until the write has actually drained into the socket** — a fast producer is paced at the client's reading rate instead of accumulating unbounded data in the server's outbound buffer. Because virtual threads make blocking cheap, this costs nothing when the client keeps up.

A peer that stops reading (zero TCP window) would otherwise pin a writer forever — TCP's own retransmission timeout only gives up after minutes. The `server.outbound-send-timeout` budget (default 10s, `0` disables) closes any connection whose outbound side stays unwritable for that long. The watchdog is per connection and autonomous, which is what lets the **broadcaster stay fire-and-forget**: it never waits on its slowest member — a stalled room member is closed by the watchdog while broadcasts to everyone else continue unaffected.

Ordinary request/response writes are bounded by their own size (the handler materialises the response first) and are not policed.

### WebSocket Interceptor Scoping

Interceptors wrap inbound WebSocket messages (chain of responsibility, mirroring the AOP idiom). They are **route-scoped only**: `WsRouter.Builder.intercept(path, interceptor...)` attaches to exactly one route; execution order is registration order, and naming an unregistered path fails the build. Full power: observe, filter (short-circuit) and rewrite the message — the right home for per-route codecs and protocol framing.

There is deliberately no global collection: an interceptor bean cannot silently touch every connection of an application. Registration lives in the route declaration, where a reader can see it — the same explicitness the HTTP layer applies to middleware. App-wide concerns that genuinely need no per-route cooperation (metrics, tracing) are the framework's own job, not an invitation for unregistered beans to hook every message.


* * *

## Why Interface-Based AOP?

Summer uses JDK dynamic proxies only. If a bean annotated with AOP-related annotations does not implement an interface, Summer will fail at startup.

This keeps the core predictable and avoids subclass-based proxy complexity. Explicit behavior via contracts is always preferred over implicitly intercepting hidden class methods.

> **TIP: Preventing the AOP "Self-Invocation" Trap**
>
> Because Summer uses standard JDK dynamic proxies, internal method calls (`this.doSomething()`) bypass the proxy and interceptors. Instead of using heavy bytecode manipulation (like CGLIB) to force interceptions, Summer embraces **Architecture as Code**. 
> Projects initialized via `summer-cli` automatically include a pre-configured **ArchUnit** test suite. This test acts as a strict guardrail, instantly failing the build if it detects self-invocation of any AOP-annotated methods (e.g. `@Transactional`) and guiding developers to properly extract the method to a separate component.

* * *

## Security & Middleware

Summer intentionally does not ship with a full security framework or built-in rate limiting. 

Authentication and authorization are expected to be implemented at the HTTP boundary via middleware. This keeps the framework minimal and avoids baking complex security policies into the core. You can write middlewares to enhance:

*   Authentication / Authorization
*   Rate limiting
*   CORS
*   Request logging
*   Error mapping

These are just functions. No container hooks required.

* * *

## When to use Summer vs Spring

**When to use Summer:**
*   You want a **minimal** stack for small to medium CRUD APIs
*   You value **explicit execution**, clarity, and a small dependency surface
*   You’re happy to implement simple features as **middleware**
*   You don’t need heavy ecosystem modules

**When NOT to use Summer:**
*   You need **Spring Security** / OAuth2 / SSO / advanced RBAC
*   You rely heavily on Spring’s ecosystem (Starters, Spring Data, Actuator, etc.)
*   You need complex transaction semantics or large-scale integration
*   You need complex lifecycle hooks

* * *

## What Summer Actually Demonstrates

Summer is not primarily about replacing Spring.

It is a didactic reconstruction of the minimal runtime model
behind most modern CRUD frameworks.

It exists to make the invisible visible.

* * *

## Acknowledgements & Homage

Summer was not built in a vacuum. It stands on the shoulders of giants and is deeply inspired by the design philosophies of several pioneering projects:

* **Spring Framework**: For defining what modern Java enterprise development looks like. The elegant annotation-driven programming model (Inversion of Control, AOP, `@Component`) that Java developers know and love was mainstreamed by Spring. Summer proudly adopts this familiar developer experience while replacing its heavy runtime reflection with compile-time AOT.
* **Gin (Go)**: For proving that a micro-framework doesn't need to be massive to be powerful. Gin's philosophy of explicit routing, minimal overhead, and straightforward developer experience heavily inspired Summer's design. Summer is, in many ways, an attempt to write Go-like Web APIs in modern Java.
* **Micronaut & Quarkus**: For pioneering the Ahead-of-Time (AOT) compilation and reflection-free DI movement in the Java ecosystem. They proved that Java doesn't have to be slow to start or memory-hungry. Summer builds upon this movement with its own bespoke, ultra-lightweight AOT engine tailored exclusively for Java Virtual Threads.

> *It is not a Spring replacement. It is not a better Spring. It is a narrower one.*
