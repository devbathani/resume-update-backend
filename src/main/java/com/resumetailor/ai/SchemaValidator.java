package com.resumetailor.ai;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/** JSON Schema (2020-12) validation of model output. Returns readable errors to send back to the model. */
public final class SchemaValidator {

    private static final SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
    private static final Map<String, Schema> CACHE = new ConcurrentHashMap<>();

    private SchemaValidator() {
    }

    /** @return empty when valid */
    public static String errors(JsonNode schema, JsonNode value) {
        Schema compiled = CACHE.computeIfAbsent(schema.toString(), k -> REGISTRY.getSchema(schema));
        List<Error> errors = compiled.validate(value);
        return errors.stream().limit(12).map(Error::toString).collect(Collectors.joining("; "));
    }
}
