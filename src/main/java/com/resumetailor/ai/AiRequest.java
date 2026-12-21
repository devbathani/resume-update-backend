package com.resumetailor.ai;

import tools.jackson.databind.JsonNode;

import java.util.List;

/**
 * One structured step: the model must submit {@code toolName}'s arguments, which must match
 * {@code parameters} (a JSON Schema). content holds Responses API input blocks (input_text / input_image).
 * payload is the same data as structured JSON, used by the fake provider.
 */
public record AiRequest(String operation, String instructions, List<JsonNode> content, JsonNode payload,
                        String toolName, String toolDescription, JsonNode parameters, int maxOutputTokens) {
}
