package com.github.dropguard.summer.fixtures.di.configprops;

import com.github.dropguard.summer.core.config.ConfigMapping;
import com.github.dropguard.summer.core.config.WithDefault;
import com.github.dropguard.summer.core.config.WithName;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Test fixture exercising every AOT code-generation branch for the Quarkus-style
 * {@code @ConfigMapping} model: an enum, a {@code List<String>}, an explicit {@code @WithName} key
 * rename, and a {@code @WithDefault}. Used to verify the generated {@code $$ConfigImpl} binds all
 * return types identically under both the Runtime and AOT engines.
 */
@ConfigMapping(prefix = "web")
public interface WebConfig {

    enum RouterType {
        RADIX_TREE,
        LINEAR
    }

    @WithDefault("RADIX_TREE")
    RouterType routerType();

    @WithDefault("")
    List<String> allowedOrigins();

    @WithName("max-conn")
    @WithDefault("100")
    int maxConn();

    String host();

    List<Long> retryDelays();

    List<RouterType> routerTypes();

    Collection<String> labels();

    List<Number> numbers();

    @WithName("numbers")
    List<? extends Number> boundedNumbers();

    @WithDefault("3, 4")
    List<Integer> retryCounts();

    @WithDefault("[[5, '6'], [], null]")
    List<List<Long>> retryBatches();

    @WithDefault("linear, radix_tree, linear")
    Set<RouterType> fallbackRouters();

    @WithDefault("[{http: '7', ws: 8}]")
    List<Map<String, Long>> budgets();
}
