package com.datalabel.service;

import com.datalabel.template.types.FaceIdentifyTemplate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FaceIdentifyTemplateTest {
    final ObjectMapper m = new ObjectMapper();
    final FaceIdentifyTemplate t = new FaceIdentifyTemplate();
    JsonNode j(String s) { try { return m.readTree(s); } catch (Exception e) { throw new RuntimeException(e); } }
    final JsonNode cfg = j("{\"allowNewName\":true,\"extraChoices\":[\"different_people\",\"not_a_face\"],\"maxImages\":12}");
    final JsonNode payload = j("{\"images\":[\"u1\",\"u2\"],\"candidates\":[{\"id\":\"p1\",\"name\":\"Ada\"},{\"id\":7,\"name\":\"Grace\"}]}");

    void badConfig(String c) { assertThatThrownBy(() -> t.validateConfig(j(c))).isInstanceOf(IllegalArgumentException.class); }
    void badAnswer(JsonNode c, String a) { assertThatThrownBy(() -> t.validateAnswer(c, j(a))).isInstanceOf(IllegalArgumentException.class); }
    void badPayload(String p) { assertThatThrownBy(() -> t.validatePayload(cfg, j(p))).isInstanceOf(IllegalArgumentException.class); }

    // ---- config ----
    @Test void defaultsAndFullConfigPass() {
        t.validateConfig(j("{}"));
        t.validateConfig(null);
        t.validateConfig(cfg);
        t.validateConfig(j("{\"extraChoices\":[],\"maxImages\":1,\"allowNewName\":false}"));
    }
    @Test void badConfigIsRejected() {
        badConfig("[]");
        badConfig("{\"allowNewName\":\"yes\"}");
        badConfig("{\"extraChoices\":\"x\"}");
        badConfig("{\"extraChoices\":[\"a\",\"a\"]}");
        badConfig("{\"extraChoices\":[\" \"]}");
        badConfig("{\"extraChoices\":[1]}");
        badConfig("{\"maxImages\":0}");
        badConfig("{\"maxImages\":51}");
        badConfig("{\"maxImages\":2.5}");
    }

    // ---- answers ----
    @Test void eachAnswerShapePasses() {
        t.validateAnswer(cfg, j("{\"candidateId\":\"p1\"}"));
        t.validateAnswer(cfg, j("{\"candidateId\":7}"));
        t.validateAnswer(cfg, j("{\"newName\":\"  Linus T  \"}"));
        t.validateAnswer(cfg, j("{\"choice\":\"not_a_face\"}"));
        t.validateAnswer(cfg, j("{\"skip\":true}"));
        t.validateAnswer(j("{}"), j("{\"choice\":\"different_people\"}"));   // default extra choices
    }
    @Test void badAnswersAreRejected() {
        badAnswer(cfg, "{}");
        badAnswer(cfg, "[]");
        badAnswer(cfg, "{\"candidateId\":\"p1\",\"skip\":true}");
        badAnswer(cfg, "{\"candidateId\":\"\"}");
        badAnswer(cfg, "{\"candidateId\":1.5}");
        badAnswer(cfg, "{\"newName\":\"\"}");
        badAnswer(cfg, "{\"newName\":\"   \"}");
        badAnswer(cfg, "{\"newName\":5}");
        badAnswer(cfg, "{\"newName\":\"" + "x".repeat(201) + "\"}");
        badAnswer(cfg, "{\"choice\":\"maybe\"}");
        badAnswer(cfg, "{\"skip\":false}");
        badAnswer(cfg, "{\"banana\":1}");
        badAnswer(j("{\"allowNewName\":false}"), "{\"newName\":\"Bob\"}");
        assertThatThrownBy(() -> t.validateAnswer(cfg, null)).isInstanceOf(IllegalArgumentException.class);
        t.validateAnswer(cfg, j("{\"newName\":\"" + "x".repeat(200) + "\"}"));
    }
    @Test void candidateMustBeInThisItemsCandidates() {
        t.validateAnswerForUnit(cfg, payload, j("{\"candidateId\":\"p1\"}"));
        t.validateAnswerForUnit(cfg, payload, j("{\"candidateId\":\"7\"}"));   // ids compare as text
        t.validateAnswerForUnit(cfg, payload, j("{\"candidateId\":7}"));
        assertThatThrownBy(() -> t.validateAnswerForUnit(cfg, payload, j("{\"candidateId\":\"zzz\"}")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("unknown candidateId");
        t.validateAnswerForUnit(cfg, payload, j("{\"skip\":true}"));
        assertThatThrownBy(() -> t.validateAnswerForUnit(cfg, j("{\"images\":[\"u\"]}"), j("{\"candidateId\":\"p1\"}")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- payload ----
    @Test void goodPayloadsPass() {
        t.validatePayload(cfg, payload);
        t.validatePayload(cfg, j("{\"images\":[\"u\"],\"contextImage\":\"c\",\"caption\":\"hi\",\"candidates\":[]}"));
        t.validatePayload(cfg, j("{\"images\":[\"u\"]}"));
    }
    @Test void badPayloadsAreRejected() {
        badPayload("[]");
        badPayload("{}");
        badPayload("{\"images\":[]}");
        badPayload("{\"images\":[\"\"]}");
        badPayload("{\"images\":[1]}");
        badPayload("{\"images\":[" + "\"u\",".repeat(12) + "\"u\"]}");                       // 13 > maxImages 12
        badPayload("{\"images\":[\"u\"],\"contextImage\":3}");
        badPayload("{\"images\":[\"u\"],\"caption\":3}");
        badPayload("{\"images\":[\"u\"],\"candidates\":\"x\"}");
        badPayload("{\"images\":[\"u\"],\"candidates\":[{\"id\":\"a\",\"name\":\"A\"},{\"id\":\"a\",\"name\":\"B\"}]}");
        badPayload("{\"images\":[\"u\"],\"candidates\":[{\"id\":\"a\",\"name\":\" \"}]}");
        badPayload("{\"images\":[\"u\"],\"candidates\":[{\"id\":\"\",\"name\":\"A\"}]}");
        StringBuilder many = new StringBuilder("{\"images\":[\"u\"],\"candidates\":[");
        for (int i = 0; i < 9; i++) many.append(i == 0 ? "" : ",").append("{\"id\":").append(i).append(",\"name\":\"n").append(i).append("\"}");
        badPayload(many.append("]}").toString());
        assertThatThrownBy(() -> t.validatePayload(j("{\"maxImages\":1}"), j("{\"images\":[\"a\",\"b\"]}")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- equality / aggregate ----
    @Test void answersEqualNormalises() {
        assertThat(t.answersEqual(cfg, j("{\"newName\":\" Ada   Lovelace \"}"), j("{\"newName\":\"ada lovelace\"}"))).isTrue();
        assertThat(t.answersEqual(cfg, j("{\"candidateId\":7}"), j("{\"candidateId\":\"7\"}"))).isTrue();
        assertThat(t.answersEqual(cfg, j("{\"candidateId\":\"7\"}"), j("{\"newName\":\"7\"}"))).isFalse();
        assertThat(t.answersEqual(cfg, j("{\"skip\":true}"), j("{\"skip\":true}"))).isTrue();
        assertThat(t.answersEqual(cfg, j("{\"choice\":\"not_a_face\"}"), j("{\"choice\":\"different_people\"}"))).isFalse();
        assertThat(t.agreementScore(cfg, j("{\"skip\":true}"), j("{\"choice\":\"not_a_face\"}"))).isEqualTo(0.0);
    }
    @Test void aggregateSingleMajorityTieAndEmpty() {
        assertThat(t.aggregate(cfg, List.of(j("{\"candidateId\":\"p1\"}")))).isEqualTo(j("{\"candidateId\":\"p1\"}"));
        assertThat(t.aggregate(cfg, List.of(j("{\"newName\":\"  Bob  Ray \"}")))).isEqualTo(j("{\"newName\":\"Bob Ray\"}"));
        assertThat(t.aggregate(cfg, List.of(j("{\"candidateId\":\"p1\"}"), j("{\"candidateId\":\"p2\"}"), j("{\"candidateId\":\"p2\"}"))))
                .isEqualTo(j("{\"candidateId\":\"p2\"}"));
        var a = t.aggregate(cfg, List.of(j("{\"candidateId\":\"p2\"}"), j("{\"candidateId\":\"p1\"}")));
        var b = t.aggregate(cfg, List.of(j("{\"candidateId\":\"p1\"}"), j("{\"candidateId\":\"p2\"}")));
        assertThat(a).isEqualTo(b);                                    // deterministic tie-break
        assertThat(t.aggregate(cfg, List.of())).isNull();
    }
    @Test void schemasDescribeTheType() {
        assertThat(t.type()).isEqualTo("FACE_IDENTIFY");
        assertThat(t.variantSchema().get("fields")).hasSize(3);
        assertThat(t.payloadSchema().get("exampleUnit").get("payload").get("candidates")).hasSize(2);
    }
    @Test void payloadSchemaRequiresOnlyImagesBecauseCandidatesMayBeOmitted() {
        assertThat(t.payloadSchema().get("requiredFields")).hasSize(1);
        assertThat(t.payloadSchema().get("requiredFields").get(0).asText()).isEqualTo("images");
        t.validatePayload(cfg, j("{\"images\":[\"u\"]}"));   // what the schema now says is allowed really is
    }
    @Test void onlyASkipAnswerIsASkip() {
        assertThat(t.isSkip(j("{\"skip\":true}"))).isTrue();
        assertThat(t.isSkip(j("{\"candidateId\":\"p1\"}"))).isFalse();
        assertThat(t.isSkip(j("{\"newName\":\"x\"}"))).isFalse();
        assertThat(t.isSkip(j("{\"choice\":\"not_a_face\"}"))).isFalse();
        assertThat(t.isSkip(null)).isFalse();
    }
}
