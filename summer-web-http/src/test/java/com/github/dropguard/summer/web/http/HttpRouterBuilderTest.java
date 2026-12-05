package com.github.dropguard.summer.web.http;

import static org.junit.jupiter.api.Assertions.*;

import com.github.dropguard.summer.web.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class HttpRouterBuilderTest {

    @Test
    void shouldBuildSimpleRoutes() throws Exception {
        AtomicReference<String> result = new AtomicReference<>();

        HttpRouter router =
                new HttpRouter.Builder(RadixTreeHttpRouter::new)
                        .get(
                                "/hello",
                                ctx -> {
                                    result.set("hello");
                                })
                        .post(
                                "/world",
                                ctx -> {
                                    result.set("world");
                                })
                        .build();

        router.route(ctx(HttpMethod.GET, "/hello"));
        assertEquals("hello", result.get());

        router.route(ctx(HttpMethod.POST, "/world"));
        assertEquals("world", result.get());
    }

    @Test
    void shouldBuildRoutesWithGroup() throws Exception {
        AtomicReference<String> result = new AtomicReference<>();

        HttpRouter router =
                new HttpRouter.Builder(RadixTreeHttpRouter::new)
                        .group(
                                "/api/v1",
                                v1 -> {
                                    v1.get(
                                            "/users",
                                            ctx -> {
                                                result.set("list");
                                            });
                                    v1.get(
                                            "/users/{id}",
                                            ctx -> {
                                                result.set("get:" + ctx.request().pathParam("id"));
                                            });
                                })
                        .build();

        router.route(ctx(HttpMethod.GET, "/api/v1/users"));
        assertEquals("list", result.get());

        router.route(ctx(HttpMethod.GET, "/api/v1/users/42"));
        assertEquals("get:42", result.get());
    }

    @Test
    void shouldBuildRoutesWithMount() throws Exception {
        AtomicReference<String> result = new AtomicReference<>();

        HttpRouter router =
                new HttpRouter.Builder(RadixTreeHttpRouter::new)
                        .mount(
                                r -> {
                                    r.get(
                                            "/mounted",
                                            ctx -> {
                                                result.set("mounted");
                                            });
                                })
                        .build();

        router.route(ctx(HttpMethod.GET, "/mounted"));
        assertEquals("mounted", result.get());
    }

    @Test
    void shouldSupportFluentChaining() {
        HttpRouter.Builder builder = new HttpRouter.Builder(RadixTreeHttpRouter::new);

        HttpRouter.Builder result =
                builder.get("/a", ctx -> {})
                        .post("/b", ctx -> {})
                        .put("/c", ctx -> {})
                        .delete("/d", ctx -> {});

        assertSame(builder, result);
    }

    @Test
    void shouldSupportNestedGroups() throws Exception {
        AtomicReference<String> result = new AtomicReference<>();

        HttpRouter router =
                new HttpRouter.Builder(RadixTreeHttpRouter::new)
                        .group(
                                "/api",
                                api -> {
                                    api.group(
                                            "/v1",
                                            v1 -> {
                                                v1.get(
                                                        "/users",
                                                        ctx -> {
                                                            result.set("nested");
                                                        });
                                            });
                                })
                        .build();

        router.route(ctx(HttpMethod.GET, "/api/v1/users"));
        assertEquals("nested", result.get());
    }

    @Test
    void shouldApplyGroupMiddleware() throws Exception {
        AtomicReference<String> order = new AtomicReference<>("");

        Middleware auth =
                next ->
                        ctx -> {
                            order.set(order.get() + "auth:");
                            next.handle(ctx);
                        };

        HttpRouter router =
                new HttpRouter.Builder(RadixTreeHttpRouter::new)
                        .group(
                                "/api",
                                api -> {
                                    api.use(auth);
                                    api.get(
                                            "/protected",
                                            ctx -> {
                                                order.set(order.get() + "handler");
                                            });
                                })
                        .build();

        router.route(ctx(HttpMethod.GET, "/api/protected"));
        assertEquals("auth:handler", order.get());
    }

    @Test
    void shouldRestoreNestedGroupScopesAfterCallbackFailures() throws Exception {
        List<String> calls = new ArrayList<>();
        HttpRouter.Builder builder = new HttpRouter.Builder(RadixTreeHttpRouter::new);
        Handler handler = ctx -> calls.add("handler");
        IllegalStateException innerFailure = new IllegalStateException("inner");
        IllegalStateException outerFailure = new IllegalStateException("outer");
        builder.use(recordingMiddleware(calls, "global"));
        Consumer<HttpRouter.Builder> failingInnerGroup =
                inner -> {
                    inner.use(recordingMiddleware(calls, "inner"));
                    inner.get("/registered", handler);
                    throw innerFailure;
                };

        assertSame(
                outerFailure,
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                builder.group(
                                        "/outer",
                                        outer -> {
                                            outer.use(recordingMiddleware(calls, "outer"));
                                            assertSame(
                                                    innerFailure,
                                                    assertThrows(
                                                            IllegalStateException.class,
                                                            () ->
                                                                    outer.group(
                                                                            "/inner",
                                                                            failingInnerGroup)));
                                            outer.get("/after", handler);
                                            throw outerFailure;
                                        })));
        HttpRouter router = builder.get("/after", handler).build();
        router.route(ctx(HttpMethod.GET, "/outer/inner/registered"));
        router.route(ctx(HttpMethod.GET, "/outer/after"));
        router.route(ctx(HttpMethod.GET, "/after"));
        assertEquals(
                List.of(
                        "global", "outer", "inner", "handler", "global", "outer", "handler",
                        "global", "handler"),
                calls);
    }

    private static Middleware recordingMiddleware(List<String> calls, String name) {
        return next ->
                ctx -> {
                    calls.add(name);
                    next.handle(ctx);
                };
    }

    private HttpContext ctx(HttpMethod method, String path) {
        Request req = new Request(method, path, null, null, new byte[0]);
        return new HttpContext(req);
    }
}
