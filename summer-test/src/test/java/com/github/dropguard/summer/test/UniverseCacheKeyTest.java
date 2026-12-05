package com.github.dropguard.summer.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.github.dropguard.summer.core.Engine;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The universe cache reuses a universe purely on {@link UniverseKey#equals}/{@link
 * UniverseKey#hashCode} equality — a bug there silently reuses the wrong universe, which manifests
 * as intermittent, unexplained test failures. This test is the compile-time guard against that
 * class of bug: the map key already guarantees the right container is returned on a hit, so the
 * equality contract must be pinned here rather than trusting a runtime check.
 */
class UniverseKeyTest {

    private static final UniverseKey A =
            UniverseKey.of("p1", List.of("com.X", "com.Y"), Engine.RUNTIME, "BuilderA");
    private static final UniverseKey B =
            UniverseKey.of("p1", List.of("com.X", "com.Y"), Engine.RUNTIME, "BuilderA");
    private static final UniverseKey DIFF_PROFILE =
            UniverseKey.of("p2", List.of("com.X", "com.Y"), Engine.RUNTIME, "BuilderA");
    private static final UniverseKey DIFF_MOCKS =
            UniverseKey.of("p1", List.of("com.X", "com.Z"), Engine.RUNTIME, "BuilderA");
    private static final UniverseKey DIFF_ENGINE =
            UniverseKey.of("p1", List.of("com.X", "com.Y"), Engine.AOT, "BuilderA");
    private static final UniverseKey DIFFERENT_BUILDER =
            UniverseKey.of("p1", List.of("com.X", "com.Y"), Engine.RUNTIME, "BuilderB");

    @Test
    void equalityAndHashCodeFollowValueContract() {
        assertEquals(A, B);
        assertEquals(B, A);
        assertEquals(A.hashCode(), B.hashCode());
        assertEquals(A, A);
        assertNotEquals(A, null);
        assertNotEquals(A, "not an UniverseKey");
    }

    @Test
    void everyUniverseDimensionDistinguishesKeys() {
        // Each input changes a value that can alter the built universe or its ownership.
        assertNotEquals(A, DIFF_PROFILE);
        assertNotEquals(A, DIFF_MOCKS);
        assertNotEquals(A, DIFF_ENGINE);
        // The test class is part of the key: shouldFail must not reuse another class's container.
        assertNotEquals(A, DIFFERENT_BUILDER);
    }

    @Test
    void mockTypeOrderIsSignificant() {
        // mockedTypes is an ordered List, so element order is part of the key.
        // (Callers that build the key from @Mock parameters normalize the order
        // via a sorted set before calling UniverseKey.of, which is why order only
        // matters here at the key level — this test pins that contract.)
        UniverseKey reordered =
                UniverseKey.of("p1", List.of("com.Y", "com.X"), Engine.RUNTIME, "BuilderA");
        assertNotEquals(A, reordered);
    }
}
