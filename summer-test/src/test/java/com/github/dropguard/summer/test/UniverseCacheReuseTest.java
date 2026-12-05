package com.github.dropguard.summer.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.dropguard.summer.core.ApplicationRunner;
import com.github.dropguard.summer.core.BeanContainer;
import com.github.dropguard.summer.core.Engine;
import com.github.dropguard.summer.test.annotation.Mock;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.Mockito;
import org.mockito.listeners.MockCreationListener;

/** Provider invocations acquire a cached container without constructing another test instance. */
class UniverseCacheReuseTest {

    interface RunnerProbe extends ApplicationRunner {}

    static final class FixtureA {
        @RegisterExtension
        static final SummerTestExtension CONFIG =
                SummerTestExtension.builder().beanClasses(Object.class).build();

        static final AtomicInteger constructions = new AtomicInteger();

        FixtureA(@Mock RunnerProbe runner) {
            constructions.incrementAndGet();
        }
    }

    static final class FixtureB {}

    static final class FixtureC {}

    @Test
    void sameKeyReturnsSameContainer() throws Exception {
        ExtensionContext context = mock(ExtensionContext.class);
        ExtensionContext.Store store = mock(ExtensionContext.Store.class);
        Map<Object, Object> stored = new HashMap<>();
        doReturn(FixtureA.class).when(context).getRequiredTestClass();
        when(context.getStore(any())).thenReturn(store);
        when(store.get(any())).thenAnswer(invocation -> stored.get(invocation.getArgument(0)));
        doAnswer(
                        invocation -> {
                            stored.put(invocation.getArgument(0), invocation.getArgument(1));
                            return null;
                        })
                .when(store)
                .put(any(), any());
        var extensions =
                new DualEngineInvocationProvider()
                        .provideTestTemplateInvocationContexts(context)
                        .findFirst()
                        .orElseThrow()
                        .getAdditionalExtensions();
        BeforeEachCallback callback =
                extensions.stream()
                        .filter(BeforeEachCallback.class::isInstance)
                        .map(BeforeEachCallback.class::cast)
                        .findFirst()
                        .orElseThrow();
        ParameterResolver resolver =
                extensions.stream()
                        .filter(ParameterResolver.class::isInstance)
                        .map(ParameterResolver.class::cast)
                        .findFirst()
                        .orElseThrow();
        AtomicInteger createdMocks = new AtomicInteger();
        MockCreationListener listener =
                (mock, settings) -> {
                    if (settings.getTypeToMock() == RunnerProbe.class) {
                        createdMocks.incrementAndGet();
                    }
                };
        long before = SummerTestLifecycle.instance().cacheHits();
        Mockito.framework().addListener(listener);
        try {
            callback.beforeEach(context);
            try (BeanContainer first = (BeanContainer) resolver.resolveParameter(null, context)) {
                callback.beforeEach(context);
                assertSame(first, resolver.resolveParameter(null, context));
                assertEquals(
                        0,
                        FixtureA.constructions.get(),
                        "provider must not construct test instances");
                assertEquals(1, createdMocks.get(), "cache hits must not create discarded mocks");
                assertEquals(1, SummerTestLifecycle.instance().cacheHits() - before);
                verify(first.getBean(RunnerProbe.class), times(1)).run(first);
            }
        } finally {
            Mockito.framework().removeListener(listener);
        }
    }

    @Test
    void differentTestClassGetsDifferentContainer() throws Exception {
        try (BeanContainer b1 =
                        SummerTestLifecycle.createUniverse(FixtureB.class, Engine.RUNTIME)
                                .container();
                BeanContainer c1 =
                        SummerTestLifecycle.createUniverse(FixtureC.class, Engine.RUNTIME)
                                .container()) {
            assertNotSame(b1, c1);
        }
    }
}
