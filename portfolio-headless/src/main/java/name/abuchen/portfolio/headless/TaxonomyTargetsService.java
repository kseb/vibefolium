package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Classifications.CLASSIFICATIONS;
import static name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jooq.DSLContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;

import name.abuchen.portfolio.headless.db.tables.records.ClassificationsRecord;
import name.abuchen.portfolio.model.Classification;

@Service
class TaxonomyTargetsService
{
    private final DSLContext database;
    private final WorkspaceService workspaces;
    private final WorkspaceRevisionService revisions;

    TaxonomyTargetsService(DSLContext database, WorkspaceService workspaces, WorkspaceRevisionService revisions)
    {
        this.database = database;
        this.workspaces = workspaces;
        this.revisions = revisions;
    }

    record Result(long dataVersion) {}

    @Transactional
    Result update(UUID workspaceId, String taxonomyId, long expectedDataVersion, JsonNode request)
    {
        var workspace = workspaces.getEntityForCurrentUser(workspaceId);
        if (!"DATABASE".equals(workspace.storageMode()))
            throw new IllegalArgumentException("Workspace is not database-backed");
        revisions.validateExpected(workspaceId, expectedDataVersion);
        var taxonomy = database.selectFrom(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(workspaceId))
                        .and(TAXONOMIES.PP_EXTERNAL_ID.eq(taxonomyId)).fetchOne();
        if (taxonomy == null)
            throw new ResourceNotFoundException("Taxonomy not found: " + taxonomyId);
        Map<String, Integer> targets = parse(request);
        var rows = database.selectFrom(CLASSIFICATIONS).where(CLASSIFICATIONS.WORKSPACE_ID.eq(workspaceId))
                        .and(CLASSIFICATIONS.TAXONOMY_ID.eq(taxonomy.getId())).fetch();
        Map<UUID, ClassificationsRecord> byId = new HashMap<>();
        Map<String, ClassificationsRecord> byExternalId = new HashMap<>();
        rows.forEach(row -> { byId.put(row.getId(), row); byExternalId.put(row.getPpExternalId(), row); });
        validateHierarchy(byId);
        Set<UUID> affectedParents = new HashSet<>();
        Map<UUID, Integer> desired = new LinkedHashMap<>();
        targets.forEach((externalId, weight) -> {
            if (Classification.UNASSIGNED_ID.equals(externalId) || Classification.VIRTUAL_ROOT.equals(externalId))
                throw new IllegalArgumentException("Synthetic classifications cannot have target weights");
            var row = byExternalId.get(externalId);
            if (row == null)
                throw new ResourceNotFoundException("Classification not found in this taxonomy: " + externalId);
            if (row.getParentClassificationId() == null)
            {
                if (weight != Classification.ONE_HUNDRED_PERCENT)
                    throw new IllegalArgumentException("The taxonomy root target must remain 100%");
            }
            else
                affectedParents.add(row.getParentClassificationId());
            desired.put(row.getId(), weight);
        });
        // PP TaxonomyModel.hasWeightError checks sibling totals against 100%.
        // PP can store incomplete totals and warn; preserve those without
        // normalization. Reject over-allocation in every submitted sibling group.
        for (UUID parent : affectedParents)
        {
            long sum = rows.stream().filter(row -> parent.equals(row.getParentClassificationId()))
                            .mapToLong(row -> desired.getOrDefault(row.getId(), row.getWeightScaled())).sum();
            if (sum > Classification.ONE_HUNDRED_PERCENT)
                throw new IllegalArgumentException("Sibling target weights exceed 100% for " + byId.get(parent).getName());
        }
        boolean changed = false;
        for (var entry : desired.entrySet())
        {
            if (byId.get(entry.getKey()).getWeightScaled().intValue() == entry.getValue())
                continue;
            database.update(CLASSIFICATIONS).set(CLASSIFICATIONS.WEIGHT_SCALED, entry.getValue())
                            .where(CLASSIFICATIONS.WORKSPACE_ID.eq(workspaceId))
                            .and(CLASSIFICATIONS.ID.eq(entry.getKey())).execute();
            changed = true;
        }
        return new Result(changed ? revisions.advance(workspaceId) : expectedDataVersion);
    }

    private static Map<String, Integer> parse(JsonNode request)
    {
        if (request == null || !request.isObject() || request.size() != 1 || !request.path("targets").isArray()
                        || request.path("targets").isEmpty())
            throw new IllegalArgumentException("Provide a nonempty targets array only");
        Map<String, Integer> targets = new LinkedHashMap<>();
        for (JsonNode target : request.get("targets"))
        {
            if (!target.isObject() || target.size() != 2 || !target.path("classificationId").isTextual()
                            || target.path("classificationId").asText().isBlank()
                            || !target.path("weight").isIntegralNumber() || !target.path("weight").canConvertToInt())
                throw new IllegalArgumentException("Each target requires a classificationId and an integer weight");
            int weight = target.get("weight").intValue();
            if (weight < 0 || weight > Classification.ONE_HUNDRED_PERCENT)
                throw new IllegalArgumentException("Target weight must be between 0 and 10000 (0–100%)");
            if (targets.put(target.get("classificationId").textValue(), weight) != null)
                throw new IllegalArgumentException("Duplicate classification in target update");
        }
        return targets;
    }

    private static void validateHierarchy(Map<UUID, ClassificationsRecord> rows)
    {
        if (rows.values().stream().filter(row -> row.getParentClassificationId() == null).count() != 1)
            throw new IllegalArgumentException("Taxonomy must have exactly one root");
        for (var row : rows.values())
        {
            Set<UUID> visited = new HashSet<>();
            var current = row;
            while (current != null)
            {
                if (!visited.add(current.getId()))
                    throw new IllegalArgumentException("Cyclic taxonomy hierarchy");
                UUID parent = current.getParentClassificationId();
                if (parent != null && !rows.containsKey(parent))
                    throw new IllegalArgumentException("Classification parent is outside the taxonomy");
                current = rows.get(parent);
            }
        }
    }
}
