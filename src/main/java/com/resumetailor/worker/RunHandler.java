package com.resumetailor.worker;

import com.resumetailor.domain.model.AiRun;
import tools.jackson.databind.JsonNode;

import java.util.function.Consumer;

/** One async run kind. Returns the run's result; throwing marks the run failed. */
public interface RunHandler {

    String kind();

    JsonNode execute(AiRun run, Consumer<String> stage);
}
