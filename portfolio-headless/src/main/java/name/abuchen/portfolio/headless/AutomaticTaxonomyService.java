package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Classifications.CLASSIFICATIONS;
import static name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import name.abuchen.portfolio.model.Classification;

@Service
class AutomaticTaxonomyService
{
    private final DSLContext database;
    private final WorkspaceRevisionService revisions;

    AutomaticTaxonomyService(DSLContext database, WorkspaceRevisionService revisions)
    {
        this.database = database;
        this.revisions = revisions;
    }

    @Transactional
    void ensureStandardTaxonomies(UUID workspaceId)
    {
        revisions.lock(workspaceId);
        Set<String> existingNames = database.select(TAXONOMIES.NAME).from(TAXONOMIES)
                        .where(TAXONOMIES.WORKSPACE_ID.eq(workspaceId)).fetchSet(TAXONOMIES.NAME).stream()
                        .map(AutomaticTaxonomyService::normalized).collect(java.util.stream.Collectors.toSet());
        for (AutomaticTaxonomy standard : AutomaticTaxonomy.values())
        {
            if (database.fetchExists(TAXONOMIES, TAXONOMIES.WORKSPACE_ID.eq(workspaceId)
                            .and(TAXONOMIES.MANAGED_KEY.eq(standard.key))))
                continue;
            // A name match alone is not provenance. Keep the imported/custom taxonomy untouched and
            // create a clearly distinct managed taxonomy instead of silently claiming user assignments.
            create(workspaceId, standard, matchesExistingCustomTaxonomy(existingNames, standard)
                            ? "Automatic " + standard.displayName : standard.displayName); //$NON-NLS-1$
        }
    }

    private void create(UUID workspaceId, AutomaticTaxonomy standard, String displayName)
    {
        int taxonomyRank = database.select(DSL.coalesce(DSL.max(TAXONOMIES.RANK), -1).plus(1))
                        .from(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(workspaceId)).fetchSingle().value1();
        UUID taxonomyId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        database.insertInto(TAXONOMIES).set(TAXONOMIES.ID, taxonomyId).set(TAXONOMIES.WORKSPACE_ID, workspaceId)
                        .set(TAXONOMIES.PP_EXTERNAL_ID, standard.externalId()).set(TAXONOMIES.NAME, displayName)
                        .set(TAXONOMIES.SOURCE, AutomaticTaxonomy.SOURCE).set(TAXONOMIES.RANK, taxonomyRank)
                        .set(TAXONOMIES.VERSION, 0L).set(TAXONOMIES.CREATED_AT, now).set(TAXONOMIES.UPDATED_AT, now)
                        .set(TAXONOMIES.MANAGED_KEY, standard.key).execute();

        UUID rootId = UUID.randomUUID();
        database.insertInto(CLASSIFICATIONS).set(CLASSIFICATIONS.ID, rootId)
                        .set(CLASSIFICATIONS.WORKSPACE_ID, workspaceId).set(CLASSIFICATIONS.TAXONOMY_ID, taxonomyId)
                        .set(CLASSIFICATIONS.PP_EXTERNAL_ID, standard.rootExternalId())
                        .set(CLASSIFICATIONS.NAME, displayName).set(CLASSIFICATIONS.WEIGHT_SCALED, Classification.ONE_HUNDRED_PERCENT)
                        .set(CLASSIFICATIONS.RANK, 0).set(CLASSIFICATIONS.PP_RANK, 0).execute();
        for (int rank = 0; rank < standard.initialClassifications.size(); rank++)
            insertClassification(workspaceId, taxonomyId, rootId, standard, standard.initialClassifications.get(rank), rank);
        revisions.advance(workspaceId);
    }

    UUID ensureClassification(UUID workspaceId, UUID taxonomyId, AutomaticTaxonomy standard, String name)
    {
        var existing = database.select(CLASSIFICATIONS.ID).from(CLASSIFICATIONS)
                        .where(CLASSIFICATIONS.TAXONOMY_ID.eq(taxonomyId))
                        .and(org.jooq.impl.DSL.lower(CLASSIFICATIONS.NAME).eq(name.toLowerCase(Locale.ROOT))).fetchOne();
        if (existing != null)
            return existing.value1();
        UUID rootId = database.select(CLASSIFICATIONS.ID).from(CLASSIFICATIONS)
                        .where(CLASSIFICATIONS.TAXONOMY_ID.eq(taxonomyId))
                        .and(CLASSIFICATIONS.PARENT_CLASSIFICATION_ID.isNull()).fetchSingle(CLASSIFICATIONS.ID);
        int rank = database.selectCount().from(CLASSIFICATIONS)
                        .where(CLASSIFICATIONS.PARENT_CLASSIFICATION_ID.eq(rootId)).fetchOne(0, int.class);
        UUID id = insertClassification(workspaceId, taxonomyId, rootId, standard, name, rank);
        revisions.advance(workspaceId);
        return id;
    }

    private UUID insertClassification(UUID workspaceId, UUID taxonomyId, UUID rootId, AutomaticTaxonomy standard,
                    String name, int rank)
    {
        UUID id = UUID.randomUUID();
        String slug = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        database.insertInto(CLASSIFICATIONS).set(CLASSIFICATIONS.ID, id).set(CLASSIFICATIONS.WORKSPACE_ID, workspaceId)
                        .set(CLASSIFICATIONS.TAXONOMY_ID, taxonomyId).set(CLASSIFICATIONS.PP_EXTERNAL_ID, standard.externalId() + ":" + slug) //$NON-NLS-1$
                        .set(CLASSIFICATIONS.PARENT_CLASSIFICATION_ID, rootId).set(CLASSIFICATIONS.NAME, name)
                        .set(CLASSIFICATIONS.WEIGHT_SCALED, 0).set(CLASSIFICATIONS.RANK, rank)
                        .set(CLASSIFICATIONS.PP_RANK, rank).execute();
        return id;
    }

    private static boolean matchesExistingCustomTaxonomy(Set<String> names, AutomaticTaxonomy standard)
    {
        return switch (standard)
        {
            case ASSET_CLASS -> names.contains("asset class") || names.contains("anlageklasse"); //$NON-NLS-1$ //$NON-NLS-2$
            case COUNTRY -> names.contains("country") || names.contains("land") || names.contains("laender"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case REGION -> names.contains("region") || names.contains("regions") || names.contains("regionen"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case SECTOR -> names.contains("sector") || names.contains("sektor") || names.contains("branche sektor"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        };
    }

    private static String normalized(String value)
    {
        return java.text.Normalizer.normalize(value == null ? "" : value, java.text.Normalizer.Form.NFD) //$NON-NLS-1$
                        .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").strip(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }
}
