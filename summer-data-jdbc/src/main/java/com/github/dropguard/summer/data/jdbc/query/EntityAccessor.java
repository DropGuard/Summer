package com.github.dropguard.summer.data.jdbc.query;

import com.github.dropguard.summer.data.jdbc.EntityMetadata;
import com.github.dropguard.summer.data.jdbc.FieldMeta;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * Reads an entity's field values for mutation statements and foreign-key grouping.
 *
 * <p>This is the write-side counterpart of the reflective {@code RowMapper}: both recover entity
 * state through runtime reflection because {@code summer-aot-engine} does not yet generate
 * {@code @RowModel} accessors. Keeping the reflection here (rather than inside the builders) means
 * a future AOT accessor can replace this single class without changing the public {@code
 * QueryTemplate} API.
 */
final class EntityAccessor {

    private EntityAccessor() {}

    /**
     * Maps each snake_case column name to the entity's field value, following the same
     * field-to-column rule the RowMapper uses.
     */
    static Map<String, Object> columnValues(EntityMetadata metadata, Object entity) {
        Map<String, Object> values = new HashMap<>();
        Class<?> type = entity.getClass();
        for (FieldMeta field : metadata.fields()) {
            String column =
                    com.github.dropguard.summer.data.jdbc.RowMapperFactory.camelToSnake(
                            field.name());
            try {
                values.put(column, readField(entity, field.name(), true));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(
                        "Cannot read field '"
                                + field.name()
                                + "' from "
                                + type.getName()
                                + ". @RowModel entities must expose a record component or getter"
                                + " for every mapped field.",
                        e);
            }
        }
        return values;
    }

    static Object readField(Object entity, String fieldName, boolean suppressAccessChecks)
            throws ReflectiveOperationException {
        Method getter = entity.getClass().getMethod(fieldName);
        if (suppressAccessChecks) {
            getter.setAccessible(true);
        }
        return getter.invoke(entity);
    }
}
