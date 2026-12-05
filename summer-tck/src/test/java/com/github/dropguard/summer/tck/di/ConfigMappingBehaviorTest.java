package com.github.dropguard.summer.tck.di;

import static org.junit.jupiter.api.Assertions.*;

import com.github.dropguard.summer.core.BeanContainer;
import com.github.dropguard.summer.core.exception.MissingFieldException;
import com.github.dropguard.summer.fixtures.di.configprops.*;
import com.github.dropguard.summer.fixtures.di.root.RootService;
import com.github.dropguard.summer.test.annotation.DualEngine;
import com.github.dropguard.summer.test.annotation.SummerTest;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

@SummerTest
public class ConfigMappingBehaviorTest {

    @DualEngine
    void testYamlValuesAndInjection(BeanContainer context) {
        AppProperties props = context.getBean(AppProperties.class);
        assertEquals("summer-tck", props.name());
        assertEquals(Integer.valueOf(8080), props.port());
        assertTrue(props.verbose());
        assertSame(props, context.getBean(AppService.class).getProperties());
        assertSame(props, context.getBean(PropertiesConsumer.class).getProperties());
    }

    @DualEngine
    void testNonBeanConstructorParamsResolved(BeanContainer context) {
        TlsProperties tls = context.getBean(TlsProperties.class);
        assertNotNull(tls);
        assertTrue(tls.enabled());
        assertEquals("/path/to/cert.pem", tls.certChain());
        assertEquals(Integer.valueOf(8443), tls.port());
    }

    @DualEngine
    void testMissingFieldThrows(BeanContainer context) {
        MissingFieldConfig cfg = context.getBean(MissingFieldConfig.class);
        assertThrows(
                MissingFieldException.class,
                () -> cfg.notPresent(),
                "a @ConfigMapping field absent from YAML with no @WithDefault must throw on"
                        + " access, on both engines");
    }

    @DualEngine
    void testEmptyPrefixBindsRootYaml(BeanContainer context) {
        RootService service = context.getBean(RootService.class);
        assertNotNull(service);
        var props = service.getProperties();
        assertNotNull(props);
        assertEquals("localhost", props.root().host());
    }

    @DualEngine
    void testScalarAndCollectionTypesBoundFromYaml(BeanContainer context) {
        WebConfig web = context.getBean(WebConfig.class);
        assertEquals("web.local", web.host());
        assertEquals(WebConfig.RouterType.LINEAR, web.routerType());
        assertEquals(
                List.of("https://a.example.com", "https://b.example.com"), web.allowedOrigins());
        assertEquals(250, web.maxConn());
        assertEquals(Arrays.asList(1L, 2L, null), web.retryDelays());
        assertEquals(
                List.of(WebConfig.RouterType.LINEAR, WebConfig.RouterType.RADIX_TREE),
                web.routerTypes());
        assertEquals(List.of("42", "true"), List.copyOf(web.labels()));
        assertEquals(List.of(1, 2.5), web.numbers());
        assertEquals(List.of(1, 2.5), web.boundedNumbers());
    }

    @DualEngine
    void testCollectionDefaultsConvertedRecursively(BeanContainer context) {
        WebConfig web = context.getBean(WebConfig.class);
        assertEquals(List.of(3, 4), web.retryCounts());
        assertEquals(Arrays.asList(List.of(5L, 6L), List.of(), null), web.retryBatches());
        assertEquals(
                Set.of(WebConfig.RouterType.LINEAR, WebConfig.RouterType.RADIX_TREE),
                web.fallbackRouters());
        assertEquals(List.of(Map.of("http", 7L, "ws", 8L)), web.budgets());
    }
}
