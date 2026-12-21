package com.resumetailor.ai;

import tools.jackson.databind.JsonNode;

/** Runs one structured AI step and returns schema-valid arguments. */
public interface AiAgent {

    JsonNode submit(AiRequest request);
}
