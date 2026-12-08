package com.datalabel.template.types;

import com.datalabel.sdk.LabelingTemplate;
import com.datalabel.sdk.PayloadSchema;
import com.datalabel.sdk.TemplateType;
import com.datalabel.sdk.VariantSchema;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * <h2>Face identification ("who is this?")</h2>
 *
 * <p>One item shows a few face images (plus an optional context image) and a short list of
 * <em>per-item</em> candidate names. The worker picks a candidate, types a new name, picks an extra
 * choice ("different people", "not a face") or skips. Built for light jobs
 * ({@code minJudgments = maxJudgments = 1}, no gold) that other apps feed over the API.</p>
 *
 * <h3>Config</h3>
 * <pre>{@code { "allowNewName": true, "extraChoices": ["different_people","not_a_face"], "maxImages": 12 }}</pre>
 * All keys optional; the values above are the defaults.
 *
 * <h3>Payload</h3>
 * <pre>{@code { "images": [url,...], "contextImage": url?, "caption": "..."?, "candidates": [{"id": "p1", "name": "Ada"}, ...] }}</pre>
 * Up to {@value #MAX_CANDIDATES} candidates; ids are unique within the item (string or integer).
 *
 * <h3>Answer</h3>
 * Exactly one of {@code {candidateId}}, {@code {newName}} (trimmed, 1-{@value #MAX_NAME} chars),
 * {@code {choice}} (one of {@code extraChoices}) or {@code {skip: true}}.
 *
 * <h3>Equality / aggregation</h3>
 * Normalised: candidate ids as text; names trimmed, whitespace-collapsed, case-insensitive. Aggregation is the
 * majority answer; ties break on the lowest normalised key so the result is deterministic.
 */
@Component
public class FaceIdentifyTemplate implements LabelingTemplate {

    public static final int MAX_NAME = 200;
    public static final int MAX_CANDIDATES = 8;
    static final int DEFAULT_MAX_IMAGES = 12;
    static final int MAX_MAX_IMAGES = 50;
    static final List<String> DEFAULT_EXTRA = List.of("different_people", "not_a_face");
    private static final Set<String> ANSWER_KEYS = Set.of("candidateId", "newName", "choice", "skip");

    @Override public String type() { return TemplateType.FACE_IDENTIFY; }

    @Override public JsonNode variantSchema() {
        return VariantSchema.fields()
                .bool("allowNewName", "Allow typing a new name", true)
                .stringList("extraChoices", "Extra choices", false,
                        "Buttons besides the candidates, e.g. different_people, not_a_face.")
                .number("maxImages", "Max images per item", DEFAULT_MAX_IMAGES, "1-" + MAX_MAX_IMAGES)
                .build();
    }

    @Override public JsonNode payloadSchema() {
        return PayloadSchema.builder()
                .description("Face image URLs (loaded by the worker's browser), an optional context image and caption, "
                        + "and up to 8 candidate names that are specific to this item.")
                .requires("images")
                .example("{\"images\": [\"https://example.test/f1.jpg\", \"https://example.test/f2.jpg\"],"
                                + " \"contextImage\": \"https://example.test/group.jpg\", \"caption\": \"Birthday 2019\","
                                + " \"candidates\": [{\"id\": \"p1\", \"name\": \"Ada\"}, {\"id\": \"p2\", \"name\": \"Grace\"}]}",
                        "{\"candidateId\": \"p1\"}")
                .build();
    }

    // ---- config ----

    @Override public void validateConfig(JsonNode c) {
        if (c == null || c.isNull()) return;
        if (!c.isObject()) throw new IllegalArgumentException("face_identify config must be an object");
        if (c.has("allowNewName") && !c.get("allowNewName").isBoolean())
            throw new IllegalArgumentException("allowNewName must be a boolean");
        if (c.has("extraChoices")) {
            JsonNode e = c.get("extraChoices");
            if (!e.isArray()) throw new IllegalArgumentException("extraChoices must be an array of strings");
            Set<String> seen = new HashSet<>();
            for (JsonNode n : e) {
                if (!n.isTextual() || n.asText().isBlank())
                    throw new IllegalArgumentException("extraChoices must be non-blank strings");
                if (!seen.add(n.asText())) throw new IllegalArgumentException("duplicate extra choice: " + n.asText());
            }
        }
        if (c.has("maxImages")) {
            JsonNode m = c.get("maxImages");
            if (!m.isIntegralNumber() || m.asInt() < 1 || m.asInt() > MAX_MAX_IMAGES)
                throw new IllegalArgumentException("maxImages must be an integer between 1 and " + MAX_MAX_IMAGES);
        }
    }

    static boolean allowNewName(JsonNode c) { return c == null || !c.has("allowNewName") || c.get("allowNewName").asBoolean(true); }

    static List<String> extraChoices(JsonNode c) {
        if (c == null || !c.has("extraChoices")) return DEFAULT_EXTRA;
        List<String> out = new ArrayList<>();
        c.get("extraChoices").forEach(n -> out.add(n.asText()));
        return out;
    }

    static int maxImages(JsonNode c) { return c == null || !c.has("maxImages") ? DEFAULT_MAX_IMAGES : c.get("maxImages").asInt(); }

    // ---- payload ----

    @Override public void validatePayload(JsonNode config, JsonNode p) {
        if (p == null || !p.isObject()) throw new IllegalArgumentException("payload must be an object");
        JsonNode images = p.get("images");
        if (images == null || !images.isArray() || images.isEmpty())
            throw new IllegalArgumentException("payload.images must be a non-empty array of URLs");
        if (images.size() > maxImages(config))
            throw new IllegalArgumentException("payload.images has " + images.size() + " images; at most " + maxImages(config));
        for (JsonNode i : images)
            if (!i.isTextual() || i.asText().isBlank()) throw new IllegalArgumentException("payload.images must be non-blank URL strings");
        if (p.hasNonNull("contextImage") && (!p.get("contextImage").isTextual() || p.get("contextImage").asText().isBlank()))
            throw new IllegalArgumentException("payload.contextImage must be a URL string");
        if (p.hasNonNull("caption") && !p.get("caption").isTextual())
            throw new IllegalArgumentException("payload.caption must be a string");
        JsonNode cands = p.get("candidates");
        if (cands == null || cands.isNull()) return;
        if (!cands.isArray()) throw new IllegalArgumentException("payload.candidates must be an array");
        if (cands.size() > MAX_CANDIDATES)
            throw new IllegalArgumentException("payload.candidates has " + cands.size() + "; at most " + MAX_CANDIDATES);
        Set<String> ids = new HashSet<>();
        for (JsonNode c : cands) {
            if (!c.isObject()) throw new IllegalArgumentException("each candidate must be {id, name}");
            String id = idText(c.get("id"));
            if (id == null) throw new IllegalArgumentException("candidate id must be a non-blank string or an integer");
            if (!c.hasNonNull("name") || !c.get("name").isTextual() || c.get("name").asText().isBlank())
                throw new IllegalArgumentException("candidate '" + id + "' needs a non-blank name");
            if (!ids.add(id)) throw new IllegalArgumentException("duplicate candidate id: " + id);
        }
    }

    private static String idText(JsonNode n) {
        if (n == null) return null;
        if (n.isIntegralNumber()) return n.asText();
        if (n.isTextual() && !n.asText().isBlank()) return n.asText();
        return null;
    }

    // ---- answers ----

    @Override public void validateAnswer(JsonNode config, JsonNode a) {
        if (a == null || !a.isObject()) throw new IllegalArgumentException("answer must be an object");
        if (a.size() != 1) throw new IllegalArgumentException(
                "answer must have exactly one of candidateId, newName, choice, skip");
        String key = a.fieldNames().next();
        if (!ANSWER_KEYS.contains(key)) throw new IllegalArgumentException("unknown answer key: " + key);
        JsonNode v = a.get(key);
        switch (key) {
            case "candidateId" -> {
                if (idText(v) == null) throw new IllegalArgumentException("candidateId must be a non-blank string or integer");
            }
            case "newName" -> {
                if (!allowNewName(config)) throw new IllegalArgumentException("new names are not allowed in this job");
                if (!v.isTextual()) throw new IllegalArgumentException("newName must be a string");
                String t = v.asText().trim();
                if (t.isEmpty()) throw new IllegalArgumentException("newName must not be empty");
                if (t.length() > MAX_NAME) throw new IllegalArgumentException("newName is longer than " + MAX_NAME + " characters");
            }
            case "choice" -> {
                if (!v.isTextual() || !extraChoices(config).contains(v.asText()))
                    throw new IllegalArgumentException("invalid choice: " + v.asText());
            }
            default -> {
                if (!v.isBoolean() || !v.asBoolean()) throw new IllegalArgumentException("skip must be true");
            }
        }
    }

    @Override public void validateAnswerForUnit(JsonNode config, JsonNode payload, JsonNode answer) {
        validateAnswer(config, answer);
        if (answer.has("candidateId") && payload != null && payload.isObject()) {
            String want = idText(answer.get("candidateId"));
            boolean known = false;
            JsonNode cands = payload.get("candidates");
            if (cands != null && cands.isArray())
                for (JsonNode c : cands) if (want.equals(idText(c.get("id")))) { known = true; break; }
            if (!known) throw new IllegalArgumentException("unknown candidateId: " + want);
        }
    }

    /** Stable comparison key: ids as text, names trimmed/whitespace-collapsed/lower-cased. */
    static String key(JsonNode a) {
        if (a == null || !a.isObject()) return "?";
        if (a.has("candidateId")) return "c:" + idText(a.get("candidateId"));
        if (a.has("newName")) return "n:" + a.get("newName").asText().trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        if (a.has("choice")) return "x:" + a.get("choice").asText();
        if (a.has("skip")) return "s";
        return "?";
    }

    @Override public boolean isSkip(JsonNode a) { return a != null && a.isObject() && a.has("skip"); }

    @Override public boolean answersEqual(JsonNode config, JsonNode a, JsonNode b) { return key(a).equals(key(b)); }

    @Override public JsonNode aggregate(JsonNode config, List<JsonNode> answers) {
        if (answers == null || answers.isEmpty()) return null;
        Map<String, Integer> counts = new HashMap<>();
        Map<String, JsonNode> first = new HashMap<>();
        for (JsonNode a : answers) {
            String k = key(a);
            counts.merge(k, 1, Integer::sum);
            first.putIfAbsent(k, a);
        }
        String top = counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .map(Map.Entry::getKey).findFirst().orElse(null);
        JsonNode a = first.get(top);
        if (a.has("newName")) {   // hand back the tidy form of a typed name
            return JsonNodeFactory.instance.objectNode().put("newName", a.get("newName").asText().trim().replaceAll("\\s+", " "));
        }
        return a;
    }
}
