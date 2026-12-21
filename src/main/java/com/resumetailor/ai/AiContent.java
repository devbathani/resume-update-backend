package com.resumetailor.ai;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.Base64;

/** Responses API input blocks. */
public final class AiContent {

    private static final JsonNodeFactory F = JsonNodeFactory.instance;

    private AiContent() {
    }

    public static JsonNode text(String text) {
        return F.objectNode().put("type", "input_text").put("text", text);
    }

    public static JsonNode image(String mediaType, byte[] bytes) {
        return F.objectNode().put("type", "input_image")
                .put("image_url", "data:" + mediaType + ";base64," + Base64.getEncoder().encodeToString(bytes))
                .put("detail", "auto");
    }
}
