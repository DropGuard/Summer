package com.github.dropguard.summer.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.github.dropguard.summer.core.Engine;
import com.github.dropguard.summer.test.annotation.Mock;
import com.github.dropguard.summer.test.annotation.TestResource;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.extension.TestInstantiationException;

/** Resource startup and mock creation failures must surface even under shouldFail. */
class ShouldFailSwallowsResourceFailureTest {

    static final class BrokenResource implements TestResourceManager {
        @Override
        public Map<String, String> start() {
            throw new IllegalStateException("database container cannot start");
        }

        @Override
        public void stop() {}
    }

    @Test
    void resourceStartupFailureSurfacesEvenUnderShouldFail() throws Exception {
        assertThrows(
                TestResourceStartupException.class,
                () ->
                        SummerTestLifecycle.createUniverse(
                                FixtureWithBrokenResource.class, Engine.RUNTIME));
    }

    @Test
    void mockCreationFailureSurfacesEvenUnderShouldFail() {
        TestInstantiationException failure =
                assertThrows(
                        TestInstantiationException.class,
                        () ->
                                SummerTestLifecycle.acquireContainer(
                                        FixtureWithInvalidMock.class, Engine.RUNTIME));
        assertEquals("Failed to create mock for String", failure.getMessage());
    }

    @TestResource(BrokenResource.class)
    static final class FixtureWithBrokenResource {
        @RegisterExtension
        static SummerTestExtension ext =
                SummerTestExtension.builder()
                        .beanClasses(BrokenResource.class)
                        .shouldFail()
                        .build();
    }

    static final class FixtureWithInvalidMock {
        @RegisterExtension
        static final SummerTestExtension CONFIG =
                SummerTestExtension.builder().beanClasses(Object.class).shouldFail().build();

        FixtureWithInvalidMock(@Mock String unsupported) {}
    }
}
