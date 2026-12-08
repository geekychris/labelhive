package com.datalabel.service;

import com.datalabel.domain.*;
import com.datalabel.repository.JobRepository;
import com.datalabel.repository.UnitRepository;
import com.datalabel.sdk.TemplateRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

@Service
public class UnitService {

    private final UnitRepository units;
    private final JobRepository jobs;
    private final TemplateRegistry templates;
    private final ObjectMapper mapper;

    public UnitService(UnitRepository units, JobRepository jobs,
                       TemplateRegistry templates, ObjectMapper mapper) {
        this.units = units; this.jobs = jobs;
        this.templates = templates; this.mapper = mapper;
    }

    @Transactional
    public List<Unit> upload(Long jobId, JsonNode body) {
        Job job = jobs.findById(jobId).orElseThrow();
        ArrayNode arr;
        if (body.isArray()) arr = (ArrayNode) body;
        else if (body.has("units") && body.get("units").isArray()) arr = (ArrayNode) body.get("units");
        else throw new IllegalArgumentException("expected array of units, or { units: [...] }");

        var template = templates.get(job.getTemplateType());
        List<Unit> created = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (JsonNode item : arr) {
            String ext = item.path("externalId").asText(null);
            if (ext != null && !ext.isBlank()
                    && (!seen.add(ext) || !units.findByJobIdAndExternalIdIn(jobId, List.of(ext)).isEmpty())) {
                throw new IllegalArgumentException("duplicate externalId '" + ext
                        + "' in this job; externalIds must be unique per job (use POST /units/bulk to upsert by externalId)");
            }
            JsonNode payload = item.has("payload") ? item.get("payload") : item;
            JsonNode gold = item.has("goldAnswer") ? item.get("goldAnswer") : null;
            String externalId = item.path("externalId").asText(null);
            String goldExplanation = item.path("goldExplanation").asText(null);
            boolean isExemplar = gold != null && item.path("exemplar").asBoolean(false);

            template.validatePayload(job.getTemplateConfig(), payload);
            if (gold != null) template.validateAnswerForUnit(job.getTemplateConfig(), payload, gold);

            Unit u = Unit.builder()
                    .jobId(jobId)
                    .externalId(externalId)
                    .payload(payload)
                    .goldAnswer(gold)
                    .goldExplanation(goldExplanation)
                    .exemplar(isExemplar)
                    .source(UnitSource.UPLOADED)
                    .status(UnitStatus.OPEN)
                    .judgmentCount(0)
                    .judgmentsNeeded(Math.max(1, job.getMinJudgments()))
                    .build();
            created.add(units.save(u));
        }
        return created;
    }

    public static final int BULK_LIMIT = 5000;

    /**
     * Idempotent upsert by {@code externalId}: new → created; same content → unchanged; changed content on a unit
     * with no judgments → updated; changed content on a judged unit → locked (left as it was); an archived unit is
     * left untouched and counted in {@code archived} (only present when &gt; 0). A bad row goes to
     * {@code errors} (by index) and does not stop the others.
     */
    @Transactional
    public java.util.Map<String, Object> bulkImport(Long jobId, JsonNode body) {
        Job job = jobs.findById(jobId).orElseThrow();
        JsonNode arr = body.isArray() ? body : body.path("units");
        if (!arr.isArray()) throw new IllegalArgumentException("expected { units: [...] }");
        if (arr.size() > BULK_LIMIT)
            throw new IllegalArgumentException("at most " + BULK_LIMIT + " units per request, got " + arr.size());

        var template = templates.get(job.getTemplateType());
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (JsonNode item : arr) {
            String id = item.path("externalId").asText(null);
            if (id != null && !id.isBlank()) ids.add(id);
        }
        java.util.Map<String, Unit> existing = new java.util.HashMap<>();
        // Row-lock the existing units (ascending id) before reading them, so an archive or answer racing this import
        // is either fully before it (we see ARCHIVED) or after it; we never write a stale status over it.
        if (!ids.isEmpty()) units.lockByExternalIds(jobId, ids);
        if (!ids.isEmpty()) units.findByJobIdAndExternalIdIn(jobId, ids).forEach(u -> existing.put(u.getExternalId(), u));

        int created = 0, updated = 0, unchanged = 0, locked = 0, archived = 0;
        List<java.util.Map<String, Object>> errors = new ArrayList<>();
        int index = -1;
        for (JsonNode item : arr) {
            index++;
            String externalId = item.path("externalId").asText(null);
            try {
                if (!item.isObject()) throw new IllegalArgumentException("each unit must be an object");
                if (externalId == null || externalId.isBlank()) throw new IllegalArgumentException("externalId is required");
                if (externalId.length() > 200) throw new IllegalArgumentException("externalId is longer than 200 characters");
                if (!item.hasNonNull("payload")) throw new IllegalArgumentException("payload is required");
                JsonNode payload = item.get("payload");
                JsonNode gold = item.hasNonNull("goldAnswer") ? item.get("goldAnswer") : null;
                String explanation = item.hasNonNull("goldExplanation") ? item.get("goldExplanation").asText() : null;
                template.validatePayload(job.getTemplateConfig(), payload);
                if (gold != null) template.validateAnswerForUnit(job.getTemplateConfig(), payload, gold);
                boolean exemplar = gold != null && item.path("exemplar").asBoolean(false);

                Unit u = existing.get(externalId);
                if (u == null) {
                    u = units.save(Unit.builder().jobId(jobId).externalId(externalId).payload(payload)
                            .goldAnswer(gold).goldExplanation(explanation).exemplar(exemplar)
                            .source(UnitSource.UPLOADED).status(UnitStatus.OPEN).judgmentCount(0)
                            .judgmentsNeeded(Math.max(1, job.getMinJudgments())).build());
                    existing.put(externalId, u);
                    created++;
                } else if (u.getStatus() == UnitStatus.ARCHIVED) {
                    archived++; // never rewritten or reopened here; use POST /units/unarchive
                } else if (payload.equals(u.getPayload()) && java.util.Objects.equals(gold, u.getGoldAnswer())
                        && java.util.Objects.equals(explanation, u.getGoldExplanation())) {
                    unchanged++;
                } else if (u.getJudgmentCount() > 0) {
                    locked++;
                } else {
                    u.setPayload(payload);
                    u.setGoldAnswer(gold);
                    u.setGoldExplanation(explanation);
                    u.setExemplar(exemplar);
                    units.save(u);
                    updated++;
                }
            } catch (IllegalArgumentException | java.util.NoSuchElementException e) {
                var err = new java.util.LinkedHashMap<String, Object>();
                err.put("index", index);
                err.put("externalId", externalId);
                err.put("message", e.getMessage());
                errors.add(err);
            }
        }
        var out = new java.util.LinkedHashMap<String, Object>();
        out.put("jobId", jobId);
        out.put("created", created);
        out.put("updated", updated);
        out.put("unchanged", unchanged);
        out.put("locked", locked);
        if (archived > 0) out.put("archived", archived);
        out.put("errors", errors);
        return out;
    }

    /**
     * Archives units by external id so they are no longer served to workers (existing judgments are kept).
     * Idempotent: ids already archived count as {@code alreadyArchived}; unknown ids are listed in {@code notFound}.
     */
    @Transactional
    public java.util.Map<String, Object> archiveByExternalIds(Long jobId, JsonNode body) {
        jobs.findById(jobId).orElseThrow(() -> new java.util.NoSuchElementException("no job " + jobId));
        JsonNode arr = body == null ? null : (body.isArray() ? body : body.path("externalIds"));
        if (arr == null || !arr.isArray()) throw new IllegalArgumentException("expected { externalIds: [...] }");
        if (arr.size() > BULK_LIMIT)
            throw new IllegalArgumentException("at most " + BULK_LIMIT + " externalIds per request, got " + arr.size());
        java.util.Set<String> ids = new java.util.LinkedHashSet<>();
        for (JsonNode n : arr) {
            if (!n.isTextual() || n.asText().isBlank()) throw new IllegalArgumentException("externalIds must be non-blank strings");
            ids.add(n.asText());
        }
        java.util.Map<String, Unit> found = new java.util.HashMap<>();
        if (!ids.isEmpty()) units.findByJobIdAndExternalIdIn(jobId, ids).forEach(u -> found.put(u.getExternalId(), u));
        List<String> notFound = ids.stream().filter(i -> !found.containsKey(i)).toList();
        List<Long> toArchive = found.values().stream().filter(u -> u.getStatus() != UnitStatus.ARCHIVED).map(Unit::getId).toList();
        int archived = toArchive.isEmpty() ? 0 : units.archiveByIds(jobId, toArchive);
        var out = new java.util.LinkedHashMap<String, Object>();
        out.put("jobId", jobId);
        out.put("archived", archived);
        out.put("alreadyArchived", found.size() - archived);
        out.put("notFound", notFound);
        return out;
    }

    /**
     * Reverses {@link #archiveByExternalIds}: ARCHIVED units become COMPLETED (non-gold with judgments at or above
     * their target) or OPEN. Idempotent: units that are not archived count as {@code notArchived}; unknown ids are
     * listed in {@code notFound}. The original status is not stored, so it is derived from the judgment count.
     */
    @Transactional
    public java.util.Map<String, Object> unarchiveByExternalIds(Long jobId, JsonNode body) {
        jobs.findById(jobId).orElseThrow(() -> new java.util.NoSuchElementException("no job " + jobId));
        JsonNode arr = body == null ? null : (body.isArray() ? body : body.path("externalIds"));
        if (arr == null || !arr.isArray()) throw new IllegalArgumentException("expected { externalIds: [...] }");
        if (arr.size() > BULK_LIMIT)
            throw new IllegalArgumentException("at most " + BULK_LIMIT + " externalIds per request, got " + arr.size());
        java.util.Set<String> ids = new java.util.LinkedHashSet<>();
        for (JsonNode n : arr) {
            if (!n.isTextual() || n.asText().isBlank()) throw new IllegalArgumentException("externalIds must be non-blank strings");
            ids.add(n.asText());
        }
        java.util.Map<String, Unit> found = new java.util.HashMap<>();
        if (!ids.isEmpty()) {
            units.lockByExternalIds(jobId, ids); // before the read, so the status we see is the committed one
            units.findByJobIdAndExternalIdIn(jobId, ids).forEach(u -> found.put(u.getExternalId(), u));
        }
        List<String> notFound = ids.stream().filter(i -> !found.containsKey(i)).toList();
        int unarchived = 0;
        for (Unit u : found.values()) {
            if (u.getStatus() != UnitStatus.ARCHIVED) continue;
            u.setStatus(!u.isGold() && u.getJudgmentCount() >= u.getJudgmentsNeeded() ? UnitStatus.COMPLETED : UnitStatus.OPEN);
            units.save(u);
            unarchived++;
        }
        var out = new java.util.LinkedHashMap<String, Object>();
        out.put("jobId", jobId);
        out.put("unarchived", unarchived);
        out.put("notArchived", found.size() - unarchived);
        out.put("notFound", notFound);
        return out;
    }

    public List<Unit> list(Long jobId) { return units.findByJobId(jobId); }

    public Unit get(Long id) { return units.findById(id).orElseThrow(); }

    public long total(Long jobId) { return units.countByJobId(jobId); }
    public long goldCount(Long jobId) { return units.countByJobIdAndGoldAnswerIsNotNull(jobId); }
}
