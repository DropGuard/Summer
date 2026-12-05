package com.github.dropguard.summer.tck.invisible.fixtures.combo;

import com.github.dropguard.summer.core.Component;
import com.github.dropguard.summer.core.annotation.ConditionalOnBean;
import com.github.dropguard.summer.core.annotation.Replaces;

/** Competes with the unconditional replacer only when its feature is enabled. */
@Component
@ConditionalOnBean(ComboFeature.class)
@Replaces(ComboBaseGreeter.class)
public class ComboAlternativeGreeter implements ComboGreeter {
    @Override
    public String greet() {
        return "alternative";
    }
}
