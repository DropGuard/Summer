package com.github.dropguard.summer.aot;

import com.github.dropguard.summer.core.Internal;
import com.github.dropguard.summer.core.bean.ConfigPropertiesBean;
import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.CodeBlock;
import com.palantir.javapoet.FieldSpec;
import com.palantir.javapoet.MethodSpec;
import com.palantir.javapoet.ParameterizedTypeName;
import com.palantir.javapoet.TypeName;
import com.palantir.javapoet.TypeSpec;
import com.palantir.javapoet.WildcardTypeName;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.DotName;
import org.jboss.jandex.IndexView;
import org.jboss.jandex.MethodInfo;
import org.jboss.jandex.Type;

/**
 * Generates the strong-typed {@code $$ConfigImpl} classes and config-bean instantiation code for
 * {@code @ConfigMapping} interfaces.
 *
 * <p>Split out of {@link WireMethodGenerator}: config-binding codegen is a separate concern from DI
 * wire-body generation. Reads the Jandex index only (the AOT module is reflection-free, enforced by
 * ReflectionConfinementTest).
 */
@Internal
public final class ConfigImplGenerator {

    // Reflection-free Jandex lookups only: the AOT module must stay reflection-free (enforced by
    // ReflectionConfinementTest), so config-impl generation reads interfaces via the Jandex index
    // rather than java.lang.reflect.
    private static final DotName WITH_DEFAULT_DOT =
            DotName.createSimple("com.github.dropguard.summer.core.config.WithDefault");
    private static final DotName WITH_NAME_DOT =
            DotName.createSimple("com.github.dropguard.summer.core.config.WithName");
    private static final short ABSTRACT = 0x400;

    private final IndexView index;
    private final List<TypeSpec> configImpls = new ArrayList<>();

    /** Generated impl class name -> owning @ConfigMapping interface (collision detection). */
    private final Map<String, String> generatedImplOwners = new java.util.HashMap<>();

    public ConfigImplGenerator(IndexView index) {
        this.index = index;
    }

    /**
     * Discards previously generated config-impl TypeSpecs (called at the start of each wire pass).
     */
    public void reset() {
        configImpls.clear();
        generatedImplOwners.clear();
    }

    /**
     * Generated config-impl TypeSpecs (one per @ConfigMapping interface), written as separate
     * source files by AotContextGenerator after the main container.
     */
    public List<TypeSpec> configImpls() {
        return configImpls;
    }

    /**
     * Emits the instantiation code for a config bean: a strong-typed {@code $$ConfigImpl} for
     * {@code @ConfigMapping} interfaces, or a runtime {@code ConfigBinder.bind} delegation for
     * non-interface holders.
     */
    public void emitConfigPropertiesInstantiation(
            MethodSpec.Builder wire,
            ConfigPropertiesBean bean,
            ClassName beanClass,
            String varName,
            Map<String, Object> overrides) {
        ClassName configBinder =
                ClassName.get("com.github.dropguard.summer.core.config", "ConfigBinder");
        ClassName typeConverter =
                ClassName.get("com.github.dropguard.summer.core.config", "TypeConverter");
        String prefix = bean.configPropertiesPrefix != null ? bean.configPropertiesPrefix : "";
        // @TestProfile overrides are baked in as a BindingContext literal so the same
        // container identity (derived from override content) and binding read from one
        // explicit source and never drift (no ThreadLocal, no remove()). @WithDefault
        // values are NOT injected here: they are resolved inside the generated
        // $$ConfigImpl constructor lazily (only when the key is absent), mirroring the
        // Runtime proxy's behaviour. Injecting them eagerly as a strong override would
        // (a) force eager conversion of every default — including complex types such as
        // List, which TypeConverter cannot coerce from a String — and (b) mask YAML values.
        CodeBlock ctxLiteral;
        if (overrides.isEmpty()) {
            ctxLiteral = CodeBlock.of("$T.BindingContext.of()", configBinder);
        } else {
            ctxLiteral =
                    CodeBlock.of(
                            "$T.BindingContext.of($L)",
                            configBinder,
                            buildOverridesLiteral(overrides));
        }
        // Two target shapes, two AOT strategies, both avoiding the legacy runtime
        // binders (Jackson convertValue for records, dynamic Proxy for interfaces):
        //   - @ConfigMapping interface  -> a strong-typed $$ConfigImpl class whose
        //     final fields are copied straight from the resolved section map. No Jackson,
        //     no Proxy.
        ClassInfo targetClass = index.getClassByName(DotName.createSimple(bean.qualifiedName));
        if (targetClass != null && targetClass.isInterface()) {
            TypeSpec impl = generateConfigImpl(beanClass, targetClass);
            configImpls.add(impl);
            // All generated config-impl classes live in AotContextGenerator.PACKAGE, so the
            // reference must use that package — not the interface's own package.
            ClassName implClass =
                    ClassName.get(
                            AotContextGenerator.PACKAGE, beanClass.simpleName() + "$$ConfigImpl");
            wire.addStatement(
                    "$T $N = new $T(new $T().bindSection($L, $S))",
                    implClass,
                    varName,
                    implClass,
                    configBinder,
                    ctxLiteral,
                    prefix);
        } else {
            // Non-interface config holders (records, plain classes) fall back to the runtime
            // Jackson binder (ConfigBinder.bind). The AOT strong-typed generation targets the
            // @ConfigMapping interface path above; this branch stays a single delegation so it
            // never diverges from the Runtime engine.
            wire.addStatement(
                    "$T $N = $T.bind($L, $S, $T.class)",
                    beanClass,
                    varName,
                    configBinder,
                    ctxLiteral,
                    prefix,
                    beanClass);
        }
    }

    private static CodeBlock buildOverridesLiteral(Map<String, Object> overrides) {
        CodeBlock.Builder cb = CodeBlock.builder();
        cb.add("java.util.Map.of(");
        boolean first = true;
        for (Map.Entry<String, Object> e : overrides.entrySet()) {
            if (!first) {
                cb.add(", ");
            }
            cb.add("$S, $S", e.getKey(), String.valueOf(e.getValue()));
            first = false;
        }
        cb.add(")");
        return cb.build();
    }

    /**
     * Builds a strong-typed implementation of a {@code @ConfigMapping} config interface. Every
     * abstract method becomes a {@code final} field initialized from the section map passed to the
     * constructor. Defaults ({@code @WithDefault}) and nested mappings are resolved at
     * code-generation time via the Jandex index (the AOT module is reflection-free), so the
     * generated class binds with zero reflection at runtime. Nested config interfaces recurse into
     * their own {@code $$ConfigImpl} classes (also collected into {@link #configImpls}).
     */
    private TypeSpec generateConfigImpl(ClassName iface, ClassInfo classInfo) {
        String implName = iface.simpleName() + "$$ConfigImpl";
        String qualifiedName = classInfo.name().toString();
        // Fail fast on cross-package simple-name collisions: two @ConfigMapping interfaces with
        // the same simple name (e.g. foo.Config and bar.Config) both map to
        // generated.Config$$ConfigImpl, and the second JavaFile.writeTo would silently overwrite
        // the first — leaving the wire registering an instance of the wrong interface (runtime
        // ClassCastException, or wrong config prefix when the methods happen to match).
        String existing = generatedImplOwners.putIfAbsent(implName, qualifiedName);
        if (existing != null && !existing.equals(qualifiedName)) {
            throw new IllegalStateException(
                    "Config-impl name collision: "
                            + existing
                            + " and "
                            + qualifiedName
                            + " both map to "
                            + AotContextGenerator.PACKAGE
                            + "."
                            + implName
                            + ". Rename one of the @ConfigMapping interfaces.");
        }
        TypeSpec.Builder impl =
                TypeSpec.classBuilder(implName)
                        .addModifiers(
                                javax.lang.model.element.Modifier.PUBLIC,
                                javax.lang.model.element.Modifier.FINAL)
                        .addSuperinterface(iface);
        ClassName missingEx =
                ClassName.get(
                        "com.github.dropguard.summer.core.exception", "MissingFieldException");
        ValueConversions conversions = new ValueConversions(impl);
        MethodSpec.Builder ctor =
                MethodSpec.constructorBuilder()
                        .addModifiers(javax.lang.model.element.Modifier.PUBLIC)
                        .addParameter(ClassName.get("java.util", "Map"), "__section");
        for (MethodInfo m : classInfo.methods()) {
            if ((m.flags() & ABSTRACT) == 0) {
                continue;
            }
            String name = m.name();
            String key = resolveKey(m);
            Type ret = m.returnType();
            TypeName fieldType = configTypeName(ret);
            boolean isNestedInterface =
                    ret.kind() == Type.Kind.CLASS && !isCollectionType(ret) && isInterfaceType(ret);
            AnnotationInstance wdAnn = m.annotation(WITH_DEFAULT_DOT);
            // A required key (no @WithDefault) is stored boxed so a missing value can be
            // represented as null and the MissingFieldException deferred to the getter —
            // exactly how the Runtime proxy behaves (lazy on access). The AOT engine
            // instantiates every config bean eagerly, so an eager throw would surface configs
            // that are simply never read (e.g. an optional TLS block), diverging from Runtime.
            boolean required = wdAnn == null;
            com.palantir.javapoet.TypeName storeType =
                    (required && PrimitiveTypes.isPrimitive(ret.name().toString()))
                            ? fieldType.box()
                            : fieldType;
            impl.addField(
                    FieldSpec.builder(
                                    storeType,
                                    name,
                                    javax.lang.model.element.Modifier.PRIVATE,
                                    javax.lang.model.element.Modifier.FINAL)
                            .build());
            if (isNestedInterface) {
                ClassName nestedIface = AotTypeNames.safeClassName(ret.name().toString());
                TypeSpec nested = generateConfigImpl(nestedIface, index.getClassByName(ret.name()));
                configImpls.add(nested);
                // Nested impl also lives in AotContextGenerator.PACKAGE (all config impls do).
                ClassName nestedImpl =
                        ClassName.get(
                                AotContextGenerator.PACKAGE,
                                nestedIface.simpleName() + "$$ConfigImpl");
                ctor.addStatement(
                        "this.$N = (__section.get($S) != null) ? new $T((java.util.Map<String,"
                                + " Object>) __section.get($S)) : null",
                        name,
                        key,
                        nestedImpl,
                        key);
            } else if (wdAnn != null) {
                String wdValue = wdAnn.value().asString();
                CodeBlock coerced =
                        conversions.convert(ret, CodeBlock.of("__section.get($S)", key));
                CodeBlock defaulted = defaultExpr(ret, wdValue, conversions);
                ctor.addStatement(
                        "this.$N = (__section.get($S) != null) ? $L : $L",
                        name,
                        key,
                        coerced,
                        defaulted);
            } else {
                // Required key: store null if absent; the getter raises MissingFieldException
                // lazily (see below), matching the Runtime proxy's access-time semantics.
                CodeBlock coerced =
                        conversions.convert(ret, CodeBlock.of("__section.get($S)", key));
                ctor.addStatement(
                        "this.$N = (__section.get($S) != null) ? $L : null", name, key, coerced);
            }
            // Lazy missing-key check for required fields (matches the Runtime proxy, which
            // throws from the getter rather than at construction).
            MethodSpec.Builder getter =
                    MethodSpec.methodBuilder(name)
                            .addAnnotation(java.lang.Override.class)
                            .addModifiers(javax.lang.model.element.Modifier.PUBLIC)
                            .returns(fieldType);
            if (required) {
                getter.addStatement(
                        "if (this.$N == null) throw new $T($S, $S, $S)",
                        name,
                        missingEx,
                        key,
                        iface.simpleName(),
                        "Missing required config key '" + key + "' for " + qualifiedName);
            }
            getter.addStatement("return $N", name);
            impl.addMethod(getter.build());
        }
        impl.addMethod(ctor.build());
        for (Type enumType : conversions.enumTypes.values()) {
            impl.addMethod(enumValueHelper(enumType));
        }
        // Two DISTINCT enum types whose GENERATED helper names collide would emit uncompilable
        // code — group by the actual method name (enumValue + enumHelperSuffix) so detection is
        // aligned with the output: nested enums keep their outer class in the suffix (no false
        // positive between a.Outer$Mode and a.Other$Mode), while case-only-distinct enums (Foo
        // vs foo — the suffix uppercases the first letter to the same name) are caught. The same
        // enum returned by several methods is NOT a collision (that is the common shape).
        java.util.Map<String, List<String>> helpersByMethodName = new java.util.HashMap<>();
        for (String fq : conversions.enumTypes.keySet()) {
            String methodName = "enumValue" + enumHelperSuffix(fq);
            helpersByMethodName.computeIfAbsent(methodName, k -> new ArrayList<>()).add(fq);
        }
        for (java.util.Map.Entry<String, List<String>> e : helpersByMethodName.entrySet()) {
            if (e.getValue().stream().distinct().count() > 1) {
                throw new IllegalStateException(
                        "Config interface "
                                + qualifiedName
                                + " has two distinct enum types generating the same helper '"
                                + e.getKey()
                                + "' — rename or nest one of the enums to disambiguate");
            }
        }
        return impl.build();
    }

    private static String enumHelperSuffix(String typeName) {
        String simple = typeName.substring(typeName.lastIndexOf('.') + 1);
        return Character.toUpperCase(simple.charAt(0)) + simple.substring(1);
    }

    /**
     * The generated {@code enumValue<Type>} helper: a case-insensitive {@code values()} lookup
     * returning the exact constant, throwing on no match. Type-specific (the return type carries
     * the enum, so two enum types in one config cannot share a method — Java cannot overload by
     * return type) and reflection-free. Kept as a method so the conversion stays a single
     * expression at the field-assignment site.
     */
    private MethodSpec enumValueHelper(Type enumType) {
        String typeName = enumType.name().toString();
        com.palantir.javapoet.TypeName enumClass = AotTypeNames.parseTypeName(typeName);
        String constant = "c";
        return MethodSpec.methodBuilder("enumValue" + enumHelperSuffix(typeName))
                .addModifiers(
                        javax.lang.model.element.Modifier.PRIVATE,
                        javax.lang.model.element.Modifier.STATIC)
                .addParameter(String.class, "raw")
                .returns(enumClass)
                .beginControlFlow("for ($T $N : $T.values())", enumClass, constant, enumClass)
                .beginControlFlow("if ($N.name().equalsIgnoreCase(raw))", constant)
                .addStatement("return $N", constant)
                .endControlFlow()
                .endControlFlow()
                .addStatement(
                        "throw new IllegalArgumentException($S + raw)",
                        "No enum constant " + typeName + ": ")
                .build();
    }

    private boolean isInterfaceType(Type ret) {
        ClassInfo ci = index.getClassByName(ret.name());
        return ci != null && ci.isInterface();
    }

    private boolean isEnumType(Type ret) {
        ClassInfo ci = index.getClassByName(ret.name());
        return ci != null && ci.isEnum();
    }

    private static boolean isCollectionType(Type type) {
        return switch (type.name().toString()) {
            case "java.util.List", "java.util.Set", "java.util.Collection", "java.util.Map" -> true;
            default -> false;
        };
    }

    private static TypeName configTypeName(Type type) {
        if (type.kind() == Type.Kind.PARAMETERIZED_TYPE) {
            return ParameterizedTypeName.get(
                    AotTypeNames.safeClassName(type.name().toString()),
                    type.asParameterizedType().arguments().stream()
                            .map(ConfigImplGenerator::configTypeName)
                            .toArray(TypeName[]::new));
        }
        if (type.kind() == Type.Kind.WILDCARD_TYPE) {
            var wildcard = type.asWildcardType();
            return wildcard.superBound() != null
                    ? WildcardTypeName.supertypeOf(configTypeName(wildcard.superBound()))
                    : WildcardTypeName.subtypeOf(configTypeName(wildcard.extendsBound()));
        }
        return AotTypeNames.parseTypeName(type.name().toString());
    }

    /** Generates typed loops once per collection shape; no runtime generic introspection. */
    private final class ValueConversions {
        private final TypeSpec.Builder impl;
        private final Map<Type, String> collectionHelpers = new HashMap<>();
        private final Map<String, Type> enumTypes = new HashMap<>();

        private ValueConversions(TypeSpec.Builder impl) {
            this.impl = impl;
        }

        private CodeBlock convert(Type type, CodeBlock raw) {
            if (type.kind() == Type.Kind.WILDCARD_TYPE) {
                return convert(type.asWildcardType().extendsBound(), raw);
            }
            if (isCollectionType(type)) {
                return CodeBlock.of("$N($L)", collectionHelper(type), raw);
            }
            if (type.name().toString().equals("java.lang.Object")) {
                return raw;
            }
            if (isEnumType(type)) {
                enumTypes.putIfAbsent(type.name().toString(), type);
                return CodeBlock.of(
                        "($L == null ? null : enumValue$L(String.valueOf($L)))",
                        raw,
                        enumHelperSuffix(type.name().toString()),
                        raw);
            }
            TypeName boxed = configTypeName(type).box();
            return CodeBlock.of(
                    "($L instanceof $T ? ($T) $L : ($T) $T.convert($L, $T.class))",
                    raw,
                    boxed,
                    boxed,
                    raw,
                    boxed,
                    com.github.dropguard.summer.core.config.TypeConverter.class,
                    raw,
                    boxed);
        }

        private String collectionHelper(Type type) {
            String existing = collectionHelpers.get(type);
            if (existing != null) {
                return existing;
            }
            String name = "convertCollection" + collectionHelpers.size();
            collectionHelpers.put(type, name);
            boolean map = type.name().toString().equals("java.util.Map");
            Type objectType =
                    Type.create(DotName.createSimple("java.lang.Object"), Type.Kind.CLASS);
            List<Type> arguments =
                    type.kind() == Type.Kind.PARAMETERIZED_TYPE
                            ? type.asParameterizedType().arguments()
                            : (map ? List.of(objectType, objectType) : List.of(objectType));
            // Wildcards constrain the exposed API, while conversion uses their readable upper
            // bound.
            List<Type> valueTypes =
                    arguments.stream()
                            .map(
                                    argument ->
                                            argument.kind() == Type.Kind.WILDCARD_TYPE
                                                    ? argument.asWildcardType().extendsBound()
                                                    : argument)
                            .toList();
            TypeName localType =
                    ParameterizedTypeName.get(
                            AotTypeNames.safeClassName(type.name().toString()),
                            valueTypes.stream()
                                    .map(ConfigImplGenerator::configTypeName)
                                    .toArray(TypeName[]::new));
            MethodSpec.Builder helper =
                    MethodSpec.methodBuilder(name)
                            .addModifiers(
                                    javax.lang.model.element.Modifier.PRIVATE,
                                    javax.lang.model.element.Modifier.STATIC)
                            .returns(configTypeName(type))
                            .addParameter(Object.class, "raw")
                            .beginControlFlow("if (raw == null)")
                            .addStatement("return null")
                            .endControlFlow();
            Class<?> implementation =
                    map
                            ? HashMap.class
                            : type.name().toString().equals("java.util.Set")
                                    ? LinkedHashSet.class
                                    : ArrayList.class;
            helper.addStatement("$T result = new $T<>()", localType, implementation);
            if (map) {
                helper.beginControlFlow(
                                "for ($T.Entry<?, ?> entry : (($T<?, ?>) raw).entrySet())",
                                Map.class,
                                Map.class)
                        .addStatement(
                                "result.put($L, $L)",
                                convert(valueTypes.get(0), CodeBlock.of("entry.getKey()")),
                                convert(valueTypes.get(1), CodeBlock.of("entry.getValue()")));
            } else {
                helper.beginControlFlow("for (Object value : ($T<?>) raw)", Collection.class)
                        .addStatement(
                                "result.add($L)",
                                convert(valueTypes.getFirst(), CodeBlock.of("value")));
            }
            helper.endControlFlow().addStatement("return result");
            impl.addMethod(helper.build());
            return name;
        }
    }

    /** Builds the literal used when a key is absent but {@code @WithDefault} is present. */
    private CodeBlock defaultExpr(Type ret, String rawValue, ValueConversions conversions) {
        String typeName = ret.name().toString();
        if (isEnumType(ret)) {
            // Resolved at generation time (the jandex enum constants) so the emitted literal is the
            // exact constant — the same case-insensitive contract as the runtime value coercion.
            ClassInfo ci = index.getClassByName(ret.name());
            String exact = null;
            if (ci != null) {
                for (org.jboss.jandex.FieldInfo f : ci.fields()) {
                    // Only the enum CONSTANTS (ACC_ENUM = 0x4000): a regular field of the enum
                    // whose name case-insensitively matches the default must not be emitted as a
                    // static reference (uncompilable — it is an instance field).
                    if ((f.flags() & 0x4000) != 0 && f.name().equalsIgnoreCase(rawValue)) {
                        exact = f.name();
                        break;
                    }
                }
            }
            if (exact == null) {
                throw new com.github.dropguard.summer.core.exception.BeanCreationException(
                        "@WithDefault enum value '"
                                + rawValue
                                + "' does not match any constant of "
                                + typeName);
            }
            return CodeBlock.of("$T.$L", AotTypeNames.parseTypeName(typeName), exact);
        }
        if (isCollectionType(ret)) {
            return conversions.convert(
                    ret,
                    CodeBlock.of(
                            "$T.parseCollectionDefault($S, $L)",
                            com.github.dropguard.summer.core.config.ConfigBinder.class,
                            rawValue,
                            typeName.equals("java.util.Map")));
        }
        return conversions.convert(ret, CodeBlock.of("(($T) $S)", Object.class, rawValue));
    }

    /** Resolves the YAML key for a config interface method — the shared single source. */
    private String resolveKey(MethodInfo m) {
        AnnotationInstance wn = m.annotation(WITH_NAME_DOT);
        return com.github.dropguard.summer.core.config.ConfigBinder.resolveKey(
                m.name(), wn != null ? wn.value().asString() : null);
    }
}
