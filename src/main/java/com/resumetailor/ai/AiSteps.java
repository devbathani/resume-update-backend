package com.resumetailor.ai;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The five AI steps (TECHNICAL_PLAN.md §5) as structured requests. Prompts live in
 * resources/prompts, schemas in resources/schemas. Payloads must already be redacted.
 */
@Component
public class AiSteps {

    public enum Step {
        IMPORT("import", "submit_proof_bank", "Submit the roles, facts and education read from the resume.", 12000),
        EXTRACT("extract", "submit_requirements", "Submit the job's requirements.", 6000),
        MATCH("match", "submit_matches", "Submit which facts prove each requirement.", 4000),
        ASK("ask", "submit_questions", "Submit proof questions for each requirement.", 4000),
        REWRITE("rewrite", "submit_resume", "Submit the summary, bullets and skills.", 8000),
        FIX("fix", "submit_fixed_bullets", "Submit the rewritten bullets.", 4000);

        final String file;
        final String tool;
        final String description;
        final int maxOutputTokens;

        Step(String file, String tool, String description, int maxOutputTokens) {
            this.file = file;
            this.tool = tool;
            this.description = description;
            this.maxOutputTokens = maxOutputTokens;
        }
    }

    private final AiAgent agent;
    private final JsonMapper json;
    private final Map<Step, String> prompts = new ConcurrentHashMap<>();
    private final Map<Step, JsonNode> schemas = new ConcurrentHashMap<>();

    public AiSteps(AiAgent agent, JsonMapper json) {
        this.agent = agent;
        this.json = json;
        for (Step step : Step.values()) {
            prompts.put(step, read("/prompts/" + step.file + ".md"));
            schemas.put(step, json.readTree(read("/schemas/" + step.file + ".json")));
        }
    }

    public JsonNode run(Step step, Object payload) {
        return run(step, payload, List.of());
    }

    /** extraBlocks: e.g. a JD screenshot as an input_image block. */
    public JsonNode run(Step step, Object payload, List<JsonNode> extraBlocks) {
        JsonNode data = json.valueToTree(payload);
        List<JsonNode> content = new ArrayList<>();
        content.add(AiContent.text("<data>\n" + data + "\n</data>"));
        content.addAll(extraBlocks);
        JsonNode result = agent.submit(new AiRequest(step.file, prompts.get(step), content, data, step.tool,
                step.description, schemas.get(step), step.maxOutputTokens));
        // Agents must validate already; this guards the fake and any future provider.
        String errors = SchemaValidator.errors(schemas.get(step), result);
        if (!errors.isEmpty()) {
            throw new AiException(com.resumetailor.web.error.ErrorCode.AI_INVALID_OUTPUT, "Schema: " + errors);
        }
        return result;
    }

    private static String read(String path) {
        try (InputStream in = AiSteps.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Missing resource " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
