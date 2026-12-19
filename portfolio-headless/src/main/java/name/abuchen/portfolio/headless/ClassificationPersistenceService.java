package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.ClassificationAssignments.CLASSIFICATION_ASSIGNMENTS;
import static name.abuchen.portfolio.headless.db.tables.Classifications.CLASSIFICATIONS;
import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;
import static name.abuchen.portfolio.headless.db.tables.SecurityClassificationStates.SECURITY_CLASSIFICATION_STATES;
import static name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES;
import static name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.impl.DSL;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import name.abuchen.portfolio.headless.ClassificationApiDtos.ClassificationWeight;
import name.abuchen.portfolio.headless.ClassificationApiDtos.ClassificationCoverage;
import name.abuchen.portfolio.headless.ClassificationApiDtos.ClassificationDimensionCoverage;
import name.abuchen.portfolio.headless.ClassificationApiDtos.ManualClassificationRequest;
import name.abuchen.portfolio.headless.ClassificationApiDtos.SecurityClassifications;
import name.abuchen.portfolio.headless.ClassificationApiDtos.SecurityTaxonomyClassification;
import name.abuchen.portfolio.headless.ClassificationApiDtos.StoredProposal;
import name.abuchen.portfolio.model.Classification;

@Service
class ClassificationPersistenceService
{
    private final DSLContext database;
    private final AutomaticTaxonomyService taxonomies;
    private final WorkspaceRevisionService revisions;
    private final ObjectMapper json;
    private final Clock clock;

    @Autowired
    ClassificationPersistenceService(DSLContext database, AutomaticTaxonomyService taxonomies,
                    WorkspaceRevisionService revisions, ObjectMapper json)
    {
        this(database, taxonomies, revisions, json, Clock.systemUTC());
    }

    ClassificationPersistenceService(DSLContext database, AutomaticTaxonomyService taxonomies,
                    WorkspaceRevisionService revisions, ObjectMapper json, Clock clock)
    {
        this.database = database;
        this.taxonomies = taxonomies;
        this.revisions = revisions;
        this.json = json;
        this.clock = clock;
    }

    record Candidate(UUID workspaceId, ClassificationSecurity security, boolean current, boolean manualOnly) {}

    /**
     * One selected dimension of a refresh: the winning provider snapshot, the
     * normalized assignments, the normalization warnings and the provenance
     * source. Carries per-dimension provenance so a single security refresh can
     * be stored atomically even when dimensions come from different providers.
     */
    record Dimension(ClassificationSnapshot snapshot, Map<String, Integer> assignments, List<String> warnings,
                    ClassificationDimensionSource source) {}

    @Transactional
    void ensureEligibility(UUID workspaceId)
    {
        revisions.lock(workspaceId);
        // Eligibility rows are operational workflow state. They are not read by
        // DatabaseClientReconstructionService and therefore do not advance dataVersion.
        for (var security : database.selectFrom(SECURITIES).where(SECURITIES.WORKSPACE_ID.eq(workspaceId)))
            for (var taxonomy : database.selectFrom(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(workspaceId))
                            .and(TAXONOMIES.MANAGED_KEY.isNotNull()))
            {
                var assignments = database.selectFrom(CLASSIFICATION_ASSIGNMENTS)
                                .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId))
                                .and(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.eq(security.getId()))
                                .and(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID.in(database.select(CLASSIFICATIONS.ID)
                                                .from(CLASSIFICATIONS).where(CLASSIFICATIONS.TAXONOMY_ID.eq(taxonomy.getId()))))
                                .fetch();
                boolean manual = assignments.stream().anyMatch(row -> "MANUAL".equals(row.getSourceType())); //$NON-NLS-1$
                var latestAuto = assignments.stream().filter(row -> "AUTO".equals(row.getSourceType())) //$NON-NLS-1$
                                .max(java.util.Comparator.comparing(row -> row.getLastRefreshedAt() == null
                                                ? OffsetDateTime.MIN : row.getLastRefreshedAt())).orElse(null);
                database.insertInto(SECURITY_CLASSIFICATION_STATES)
                                .set(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID, workspaceId)
                                .set(SECURITY_CLASSIFICATION_STATES.SECURITY_ID, security.getId())
                                .set(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID, taxonomy.getId())
                                .set(SECURITY_CLASSIFICATION_STATES.IDENTIFIER_FINGERPRINT,
                                                classificationSecurity(security).fingerprint())
                                .set(SECURITY_CLASSIFICATION_STATES.MANAGEMENT_MODE, manual ? "MANUAL" : "AUTO") //$NON-NLS-1$ //$NON-NLS-2$
                                .set(SECURITY_CLASSIFICATION_STATES.STATUS, manual || latestAuto != null ? "CURRENT" : "ELIGIBLE") //$NON-NLS-1$ //$NON-NLS-2$
                                .set(SECURITY_CLASSIFICATION_STATES.PROVIDER, latestAuto == null ? null : latestAuto.getProvider())
                                .set(SECURITY_CLASSIFICATION_STATES.PROVIDER_KEY, latestAuto == null ? null : latestAuto.getProviderKey())
                                .set(SECURITY_CLASSIFICATION_STATES.PROVIDER_VERSION, latestAuto == null ? null : latestAuto.getProviderVersion())
                                .set(SECURITY_CLASSIFICATION_STATES.PROVIDER_QUALITY, latestAuto == null ? null : latestAuto.getProviderQuality())
                                .set(SECURITY_CLASSIFICATION_STATES.EXPOSURE_BASIS, latestAuto == null ? null : latestAuto.getExposureBasis())
                                .set(SECURITY_CLASSIFICATION_STATES.NORMALIZATION_VERSION, latestAuto == null ? null : latestAuto.getNormalizationVersion())
                                .set(SECURITY_CLASSIFICATION_STATES.AS_OF_DATE, latestAuto == null ? null : latestAuto.getAsOfDate())
                                .set(SECURITY_CLASSIFICATION_STATES.LAST_SUCCESS_AT, latestAuto == null ? null : latestAuto.getLastRefreshedAt())
                                .onConflictDoNothing().execute();
            }
    }

    @Transactional
    List<Candidate> candidates(UUID workspaceId, UUID selectedSecurity, OffsetDateTime staleBefore, boolean force)
    {
        ensureEligibility(workspaceId);
        return collectCandidates(workspaceId, selectedSecurity, staleBefore, force);
    }

    /**
     * Read-only staleness detection used by the demand-driven refresh path. It
     * must not create eligibility state (the eligibility rows are created at
     * import time), so that viewing a taxonomy or rebalancing never writes.
     */
    @Transactional(readOnly = true)
    List<Candidate> staleCandidates(UUID workspaceId, UUID selectedSecurity, OffsetDateTime staleBefore)
    {
        return collectCandidates(workspaceId, selectedSecurity, staleBefore, false);
    }

    private List<Candidate> collectCandidates(UUID workspaceId, UUID selectedSecurity, OffsetDateTime staleBefore,
                    boolean force)
    {
        selectedSecurity = selectedSecurity == null ? null : resolveSecurityId(workspaceId, selectedSecurity);
        var selectedCondition = selectedSecurity == null ? currentHoldingCondition(workspaceId)
                        : SECURITIES.ID.eq(selectedSecurity);
        var securities = database.selectFrom(SECURITIES)
                        .where(SECURITIES.WORKSPACE_ID.eq(workspaceId).and(selectedCondition)).fetch();
        List<Candidate> answer = new ArrayList<>();
        for (var security : securities)
        {
            var states = database.selectFrom(SECURITY_CLASSIFICATION_STATES)
                            .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId))
                            .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(security.getId())).fetch();
            boolean manualOnly = !states.isEmpty() && states.stream().allMatch(state -> "MANUAL".equals(state.getManagementMode())); //$NON-NLS-1$
            boolean due = force || states.stream().anyMatch(state -> "AUTO".equals(state.getManagementMode()) //$NON-NLS-1$
                            && (state.getLastSuccessAt() == null || state.getLastSuccessAt().isBefore(staleBefore)
                                            || !Integer.valueOf(ClassificationNormalization.VERSION)
                                                            .equals(state.getNormalizationVersion())
                                            || !classificationSecurity(security).fingerprint().equals(state.getIdentifierFingerprint())));
            boolean current = states.stream().anyMatch(state -> "AUTO".equals(state.getManagementMode()) //$NON-NLS-1$
                            && state.getLastSuccessAt() != null);
            if (due)
                answer.add(new Candidate(workspaceId, classificationSecurity(security), current, manualOnly));
        }
        return answer;
    }

    @Transactional
    int storeSnapshot(Candidate candidate, ClassificationSnapshot snapshot, ClassificationNormalization.Normalized normalized,
                    boolean applyImmediately)
    {
        revisions.lock(candidate.workspaceId());
        if (!hasCurrentIdentifiers(candidate))
            return 0;
        int changes = 0;
        boolean ppVisibleChange = false;
        for (Map.Entry<AutomaticTaxonomy, Map<String, Integer>> dimension : normalized.assignments().entrySet())
        {
            var taxonomy = database.selectFrom(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(candidate.workspaceId()))
                            .and(TAXONOMIES.MANAGED_KEY.eq(dimension.getKey().key)).fetchOne();
            if (taxonomy == null)
                continue;
            var state = database.selectFrom(SECURITY_CLASSIFICATION_STATES)
                            .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(candidate.workspaceId()))
                            .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(candidate.security().id()))
                            .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(taxonomy.getId())).fetchOne();
            if (state != null && "MANUAL".equals(state.getManagementMode())) //$NON-NLS-1$
                continue;
            ClassificationDimensionSource source = snapshot.source(dimension.getKey());
            StoredProposal proposal = new StoredProposal(dimension.getValue(), normalized.warnings(dimension.getKey()), snapshot.provider(),
                            snapshot.providerKey(), source.quality().name(), source.exposureBasis().name(),
                            snapshot.providerVersion(), ClassificationNormalization.VERSION, snapshot.asOfDate());
            if (applyImmediately || state != null && state.getLastSuccessAt() != null)
            {
                replaceAutoAssignments(candidate.workspaceId(), candidate.security().id(), taxonomy.getId(), dimension.getKey(), proposal);
                database.update(SECURITY_CLASSIFICATION_STATES)
                                .set(SECURITY_CLASSIFICATION_STATES.IDENTIFIER_FINGERPRINT, candidate.security().fingerprint())
                                .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(candidate.workspaceId()))
                                .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(candidate.security().id()))
                                .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(taxonomy.getId())).execute();
                ppVisibleChange = true;
                changes++;
            }
            else
            {
                OffsetDateTime now = OffsetDateTime.now(clock);
                database.update(SECURITY_CLASSIFICATION_STATES).set(SECURITY_CLASSIFICATION_STATES.STATUS, "PROPOSED") //$NON-NLS-1$
                                .set(SECURITY_CLASSIFICATION_STATES.PROVIDER, snapshot.provider())
                                .set(SECURITY_CLASSIFICATION_STATES.PROVIDER_KEY, snapshot.providerKey())
                                .set(SECURITY_CLASSIFICATION_STATES.PROVIDER_VERSION, snapshot.providerVersion())
                                .set(SECURITY_CLASSIFICATION_STATES.PROVIDER_QUALITY, source.quality().name())
                                .set(SECURITY_CLASSIFICATION_STATES.EXPOSURE_BASIS, source.exposureBasis().name())
                                .set(SECURITY_CLASSIFICATION_STATES.NORMALIZATION_VERSION, ClassificationNormalization.VERSION)
                                .set(SECURITY_CLASSIFICATION_STATES.AS_OF_DATE, snapshot.asOfDate())
                                .set(SECURITY_CLASSIFICATION_STATES.LAST_ATTEMPT_AT, now)
                                .set(SECURITY_CLASSIFICATION_STATES.IDENTIFIER_FINGERPRINT, candidate.security().fingerprint())
                                .set(SECURITY_CLASSIFICATION_STATES.MESSAGE,
                                                String.join("; ", normalized.warnings(dimension.getKey()))) //$NON-NLS-1$
                                .set(SECURITY_CLASSIFICATION_STATES.PROPOSAL, JSONB.valueOf(write(proposal)))
                                .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(candidate.workspaceId()))
                                .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(candidate.security().id()))
                                .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(taxonomy.getId())).execute();
                changes++;
            }
        }
        if (ppVisibleChange)
            revisions.advance(candidate.workspaceId());
        return changes;
    }

    /**
     * Stores all dimensions of one security refresh in a single transaction so
     * {@code dataVersion} advances exactly once per logical mutation batch and
     * the reconstructed Client cache is invalidated only after commit. A
     * dimension whose effective assignments are unchanged updates only the
     * operational state and does not advance the revision.
     */
    @Transactional
    int storeRefresh(Candidate candidate, Map<AutomaticTaxonomy, Dimension> dimensions)
    {
        revisions.lock(candidate.workspaceId());
        if (!hasCurrentIdentifiers(candidate))
            return 0;
        boolean ppVisibleChange = false;
        int changes = 0;
        for (Map.Entry<AutomaticTaxonomy, Dimension> entry : dimensions.entrySet())
        {
            var taxonomyKey = entry.getKey();
            var dimension = entry.getValue();
            var taxonomy = database.selectFrom(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(candidate.workspaceId()))
                            .and(TAXONOMIES.MANAGED_KEY.eq(taxonomyKey.key)).fetchOne();
            if (taxonomy == null)
                continue;
            var state = database.selectFrom(SECURITY_CLASSIFICATION_STATES)
                            .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(candidate.workspaceId()))
                            .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(candidate.security().id()))
                            .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(taxonomy.getId())).fetchOne();
            if (state != null && "MANUAL".equals(state.getManagementMode())) //$NON-NLS-1$
                continue;
            StoredProposal proposal = new StoredProposal(dimension.assignments(), dimension.warnings(),
                            dimension.snapshot().provider(), dimension.snapshot().providerKey(),
                            dimension.source().quality().name(), dimension.source().exposureBasis().name(),
                            dimension.snapshot().providerVersion(), ClassificationNormalization.VERSION,
                            dimension.snapshot().asOfDate());
            if (existingAutoAssignmentsMatch(candidate, taxonomy.getId(), proposal))
                refreshOperationalState(candidate, taxonomy.getId(), proposal);
            else
            {
                replaceAutoAssignments(candidate.workspaceId(), candidate.security().id(), taxonomy.getId(), taxonomyKey,
                                proposal);
                database.update(SECURITY_CLASSIFICATION_STATES)
                                .set(SECURITY_CLASSIFICATION_STATES.IDENTIFIER_FINGERPRINT, candidate.security().fingerprint())
                                .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(candidate.workspaceId()))
                                .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(candidate.security().id()))
                                .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(taxonomy.getId())).execute();
                ppVisibleChange = true;
            }
            changes++;
        }
        if (ppVisibleChange)
            revisions.advance(candidate.workspaceId());
        return changes;
    }

    @Transactional
    void recordFailure(Candidate candidate, String status, String message)
    {
        revisions.lock(candidate.workspaceId());
        if (!hasCurrentIdentifiers(candidate))
            return;
        // Provider status is operational metadata and is not reconstructed into
        // the PP Client, so failures deliberately do not advance dataVersion.
        database.update(SECURITY_CLASSIFICATION_STATES).set(SECURITY_CLASSIFICATION_STATES.STATUS, status)
                        .set(SECURITY_CLASSIFICATION_STATES.LAST_ATTEMPT_AT, OffsetDateTime.now(clock))
                        .set(SECURITY_CLASSIFICATION_STATES.MESSAGE, safe(message))
                        .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(candidate.workspaceId()))
                        .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(candidate.security().id()))
                        .and(SECURITY_CLASSIFICATION_STATES.MANAGEMENT_MODE.eq("AUTO")).execute(); //$NON-NLS-1$
    }

    private boolean hasCurrentIdentifiers(Candidate candidate)
    {
        var security = database.selectFrom(SECURITIES)
                        .where(SECURITIES.WORKSPACE_ID.eq(candidate.workspaceId()))
                        .and(SECURITIES.ID.eq(candidate.security().id())).fetchOne();
        return security != null && classificationSecurity(security).fingerprint().equals(candidate.security().fingerprint());
    }

    private boolean existingAutoAssignmentsMatch(Candidate candidate, UUID taxonomyId, StoredProposal proposal)
    {
        var rows = database.select(CLASSIFICATIONS.NAME, CLASSIFICATION_ASSIGNMENTS.WEIGHT_SCALED)
                        .from(CLASSIFICATION_ASSIGNMENTS).join(CLASSIFICATIONS)
                        .on(CLASSIFICATIONS.ID.eq(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID))
                        .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(candidate.workspaceId()))
                        .and(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.eq(candidate.security().id()))
                        .and(CLASSIFICATION_ASSIGNMENTS.SOURCE_TYPE.eq("AUTO")) //$NON-NLS-1$
                        .and(CLASSIFICATIONS.TAXONOMY_ID.eq(taxonomyId)).fetch();
        Map<String, Integer> existing = new HashMap<>();
        rows.forEach(row -> existing.merge(key(row.value1()), row.value2(), Math::addExact));
        Map<String, Integer> incoming = new HashMap<>();
        proposal.assignments().forEach((name, weight) -> incoming.merge(key(name), weight, Math::addExact));
        return existing.equals(incoming);
    }

    private void refreshOperationalState(Candidate candidate, UUID taxonomyId, StoredProposal proposal)
    {
        // Assignment set is unchanged: refresh only operational provenance, which
        // is not reconstructed into the PP Client and therefore must not advance
        // dataVersion (nor invalidate the reconstructed Client cache).
        OffsetDateTime now = OffsetDateTime.now(clock);
        database.update(SECURITY_CLASSIFICATION_STATES).set(SECURITY_CLASSIFICATION_STATES.STATUS,
                        proposal.warnings().isEmpty() ? "CURRENT" : "PARTIAL") //$NON-NLS-1$ //$NON-NLS-2$
                        .set(SECURITY_CLASSIFICATION_STATES.PROVIDER, proposal.provider())
                        .set(SECURITY_CLASSIFICATION_STATES.PROVIDER_KEY, proposal.providerKey())
                        .set(SECURITY_CLASSIFICATION_STATES.PROVIDER_VERSION, proposal.providerVersion())
                        .set(SECURITY_CLASSIFICATION_STATES.PROVIDER_QUALITY, proposal.providerQuality())
                        .set(SECURITY_CLASSIFICATION_STATES.EXPOSURE_BASIS, proposal.exposureBasis())
                        .set(SECURITY_CLASSIFICATION_STATES.NORMALIZATION_VERSION, proposal.normalizationVersion())
                        .set(SECURITY_CLASSIFICATION_STATES.AS_OF_DATE, proposal.asOfDate())
                        .set(SECURITY_CLASSIFICATION_STATES.LAST_ATTEMPT_AT, now)
                        .set(SECURITY_CLASSIFICATION_STATES.LAST_SUCCESS_AT, now)
                        .set(SECURITY_CLASSIFICATION_STATES.MESSAGE, String.join("; ", proposal.warnings())) //$NON-NLS-1$
                        .set(SECURITY_CLASSIFICATION_STATES.PROPOSAL, (JSONB) null)
                        .set(SECURITY_CLASSIFICATION_STATES.IDENTIFIER_FINGERPRINT, candidate.security().fingerprint())
                        .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(candidate.workspaceId()))
                        .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(candidate.security().id()))
                        .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(taxonomyId)).execute();
    }

    private static String key(String name)
    {
        return name == null ? "" : name.toLowerCase(Locale.ROOT); //$NON-NLS-1$
    }

    @Transactional
    void applyProposals(UUID workspaceId, UUID securityId)
    {
        revisions.lock(workspaceId);
        securityId = resolveSecurityId(workspaceId, securityId);
        var rows = database.select(SECURITY_CLASSIFICATION_STATES.asterisk(), TAXONOMIES.MANAGED_KEY)
                        .from(SECURITY_CLASSIFICATION_STATES).join(TAXONOMIES)
                        .on(TAXONOMIES.ID.eq(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID))
                        .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(securityId))
                        .and(SECURITY_CLASSIFICATION_STATES.STATUS.eq("PROPOSED")) //$NON-NLS-1$
                        .and(SECURITY_CLASSIFICATION_STATES.MANAGEMENT_MODE.eq("AUTO")).fetch(); //$NON-NLS-1$
        for (var row : rows)
        {
            StoredProposal proposal = read(row.get(SECURITY_CLASSIFICATION_STATES.PROPOSAL));
            AutomaticTaxonomy taxonomy = java.util.Arrays.stream(AutomaticTaxonomy.values())
                            .filter(value -> value.key.equals(row.get(TAXONOMIES.MANAGED_KEY))).findFirst().orElseThrow();
            replaceAutoAssignments(workspaceId, securityId, row.get(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID), taxonomy, proposal);
        }
        if (!rows.isEmpty())
            revisions.advance(workspaceId);
    }

    @Transactional
    void setManual(UUID workspaceId, UUID securityId, String taxonomyKey, ManualClassificationRequest request)
    {
        revisions.lock(workspaceId);
        securityId = resolveSecurityId(workspaceId, securityId);
        var taxonomy = requiredTaxonomy(workspaceId, taxonomyKey);
        if ("AUTO".equalsIgnoreCase(request.mode())) //$NON-NLS-1$
        {
            int deleted = database.deleteFrom(CLASSIFICATION_ASSIGNMENTS).where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId))
                            .and(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.eq(securityId))
                            .and(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID.in(database.select(CLASSIFICATIONS.ID)
                                            .from(CLASSIFICATIONS).where(CLASSIFICATIONS.TAXONOMY_ID.eq(taxonomy.getId())))).execute();
            database.update(SECURITY_CLASSIFICATION_STATES).set(SECURITY_CLASSIFICATION_STATES.MANAGEMENT_MODE, "AUTO") //$NON-NLS-1$
                            .set(SECURITY_CLASSIFICATION_STATES.STATUS, "ELIGIBLE").set(SECURITY_CLASSIFICATION_STATES.PROPOSAL, (JSONB) null) //$NON-NLS-1$
                            .set(SECURITY_CLASSIFICATION_STATES.LAST_SUCCESS_AT, (OffsetDateTime) null)
                            .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId))
                            .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(securityId))
                            .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(taxonomy.getId())).execute();
            if (deleted > 0)
                revisions.advance(workspaceId);
            return;
        }
        if (!"MANUAL".equalsIgnoreCase(request.mode()) || request.assignments() == null || request.assignments().isEmpty()) //$NON-NLS-1$
            throw new IllegalArgumentException("Manual classification requires at least one assignment"); //$NON-NLS-1$
        int total = request.assignments().stream().mapToInt(weight -> scaled(weight.weight())).sum();
        if (total <= 0 || total > Classification.ONE_HUNDRED_PERCENT)
            throw new IllegalArgumentException("Classification weights must be greater than 0 and at most 100%"); //$NON-NLS-1$
        database.deleteFrom(CLASSIFICATION_ASSIGNMENTS).where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId))
                        .and(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.eq(securityId))
                        .and(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID.in(database.select(CLASSIFICATIONS.ID)
                                        .from(CLASSIFICATIONS).where(CLASSIFICATIONS.TAXONOMY_ID.eq(taxonomy.getId())))).execute();
        AutomaticTaxonomy standard = automatic(taxonomyKey);
        for (var assignment : request.assignments())
            insertAssignment(workspaceId, securityId, taxonomies.ensureClassification(workspaceId, taxonomy.getId(), standard,
                            assignment.classificationName()), scaled(assignment.weight()), "MANUAL", null); //$NON-NLS-1$
        database.update(SECURITY_CLASSIFICATION_STATES).set(SECURITY_CLASSIFICATION_STATES.MANAGEMENT_MODE, "MANUAL") //$NON-NLS-1$
                        .set(SECURITY_CLASSIFICATION_STATES.STATUS, "CURRENT").set(SECURITY_CLASSIFICATION_STATES.PROPOSAL, (JSONB) null) //$NON-NLS-1$
                        .set(SECURITY_CLASSIFICATION_STATES.MESSAGE, "Manual override") //$NON-NLS-1$
                        .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(securityId))
                        .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(taxonomy.getId())).execute();
        revisions.advance(workspaceId);
    }

    @Transactional(readOnly = true)
    ClassificationSecurity researchSecurity(UUID workspaceId, UUID securityId)
    {
        UUID resolved = resolveSecurityId(workspaceId, securityId);
        return classificationSecurity(database.selectFrom(SECURITIES).where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITIES.ID.eq(resolved)).fetchOptional()
                        .orElseThrow(() -> new ResourceNotFoundException("Security not found: " + securityId))); //$NON-NLS-1$
    }

    static boolean eligibleForResearch(SecurityTaxonomyClassification taxonomy)
    {
        return "AUTO".equals(taxonomy.mode()) && taxonomy.assignments().isEmpty() && taxonomy.proposal().isEmpty(); //$NON-NLS-1$
    }

    @Transactional
    SecurityClassifications applyResearch(Candidate candidate, Map<AutomaticTaxonomy, Dimension> dimensions,
                    SecurityTaxonomyClassification replacement)
    {
        UUID workspaceId = candidate.workspaceId();
        UUID securityId = candidate.security().id();
        revisions.lock(workspaceId);
        if (!candidate.security().equals(researchSecurity(workspaceId, securityId)))
            throw researchConflict();
        var current = details(workspaceId, securityId);
        if (replacement == null)
        {
            long stillEligible = current.taxonomies().stream().filter(ClassificationPersistenceService::eligibleForResearch)
                            .map(taxonomy -> automatic(taxonomy.taxonomyKey())).filter(dimensions::containsKey).count();
            if (stillEligible != dimensions.size())
                throw researchConflict();
            storeRefresh(candidate, dimensions);
        }
        else
        {
            boolean unchanged = current.taxonomies().stream().anyMatch(taxonomy -> taxonomy.taxonomyId().equals(replacement.taxonomyId())
                            && taxonomy.mode().equals(replacement.mode()) && taxonomy.assignments().equals(replacement.assignments())
                            && taxonomy.proposal().equals(replacement.proposal()));
            if (!unchanged)
                throw researchConflict();

            var taxonomy = automatic(replacement.taxonomyKey());
            var dimension = dimensions.get(taxonomy);
            var snapshot = dimension.snapshot();
            var proposal = new StoredProposal(dimension.assignments(), dimension.warnings(), snapshot.provider(),
                            snapshot.providerKey(), dimension.source().quality().name(), dimension.source().exposureBasis().name(),
                            snapshot.providerVersion(), ClassificationNormalization.VERSION, snapshot.asOfDate());
            // A confirmed replacement is a manual override so background refreshes respect the user's choice.
            replaceAssignments(workspaceId, securityId, requiredTaxonomy(workspaceId, taxonomy.key).getId(),
                            taxonomy, proposal, "MANUAL"); //$NON-NLS-1$
            revisions.advance(workspaceId);
        }
        return details(workspaceId, securityId);
    }

    private static ClassificationResearchService.RequestError researchConflict()
    {
        return new ClassificationResearchService.RequestError(HttpStatus.CONFLICT,
                        "Classifications changed. Start a new AI search."); //$NON-NLS-1$
    }

    @Transactional
    SecurityClassifications details(UUID workspaceId, UUID securityId)
    {
        ensureEligibility(workspaceId);
        securityId = resolveSecurityId(workspaceId, securityId);
        var security = database.selectFrom(SECURITIES).where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITIES.ID.eq(securityId)).fetchOne();
        if (security == null) throw new ResourceNotFoundException("Security not found: " + securityId); //$NON-NLS-1$
        List<SecurityTaxonomyClassification> result = new ArrayList<>();
        for (var taxonomy : database.selectFrom(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(workspaceId))
                        .and(TAXONOMIES.MANAGED_KEY.isNotNull()).orderBy(TAXONOMIES.RANK))
        {
            var state = database.selectFrom(SECURITY_CLASSIFICATION_STATES)
                            .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId))
                            .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(securityId))
                            .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(taxonomy.getId())).fetchSingle();
            List<ClassificationWeight> assignments = assignmentDetails(workspaceId, securityId, taxonomy.getId());
            StoredProposal proposal = state.getProposal() == null ? null : read(state.getProposal());
            result.add(new SecurityTaxonomyClassification(taxonomy.getPpExternalId(), taxonomy.getManagedKey(), taxonomy.getName(),
                            state.getManagementMode(), state.getStatus(), assignments,
                            proposal == null ? List.of() : proposal.assignments().entrySet().stream()
                                            .map(entry -> new ClassificationWeight(null, entry.getKey(), percent(entry.getValue()))).toList(),
                            state.getProvider(), state.getProviderQuality(), state.getExposureBasis(),
                            state.getProviderVersion(), state.getNormalizationVersion(), state.getAsOfDate(),
                            state.getLastSuccessAt(), state.getMessage()));
        }
        return new SecurityClassifications(securityId, security.getName(), result);
    }

    @Transactional
    ClassificationCoverage coverage(UUID workspaceId)
    {
        ensureEligibility(workspaceId);
        var held = database.select(SECURITIES.ID).from(SECURITIES)
                        .where(SECURITIES.WORKSPACE_ID.eq(workspaceId)).and(currentHoldingCondition(workspaceId))
                        .fetchSet(SECURITIES.ID);
        List<ClassificationDimensionCoverage> dimensions = new ArrayList<>();
        for (var taxonomy : database.selectFrom(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(workspaceId))
                        .and(TAXONOMIES.MANAGED_KEY.isNotNull()).orderBy(TAXONOMIES.RANK))
        {
            int classified = held.isEmpty() ? 0 : database.selectDistinct(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID)
                            .from(CLASSIFICATION_ASSIGNMENTS).join(CLASSIFICATIONS)
                            .on(CLASSIFICATIONS.ID.eq(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID))
                            .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId))
                            .and(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.in(held))
                            .and(CLASSIFICATIONS.TAXONOMY_ID.eq(taxonomy.getId())).fetch().size();
            dimensions.add(new ClassificationDimensionCoverage(taxonomy.getManagedKey(), taxonomy.getName(),
                            classified, held.size()));
        }

        Map<String, java.util.Set<UUID>> statusSecurities = new java.util.TreeMap<>();
        if (!held.isEmpty())
            for (var state : database.selectFrom(SECURITY_CLASSIFICATION_STATES)
                            .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId))
                            .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.in(held)))
                statusSecurities.computeIfAbsent("MANUAL".equals(state.getManagementMode()) ? "MANUAL" : state.getStatus(), //$NON-NLS-1$ //$NON-NLS-2$
                                ignored -> new java.util.HashSet<>()).add(state.getSecurityId());

        Map<String, java.util.Set<UUID>> providerSecurities = new java.util.TreeMap<>();
        if (!held.isEmpty())
            for (var assignment : database.selectFrom(CLASSIFICATION_ASSIGNMENTS)
                            .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId))
                            .and(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.in(held))
                            .and(CLASSIFICATION_ASSIGNMENTS.SOURCE_TYPE.eq("AUTO")) //$NON-NLS-1$
                            .and(CLASSIFICATION_ASSIGNMENTS.PROVIDER.isNotNull()))
                providerSecurities.computeIfAbsent(assignment.getProvider(), ignored -> new java.util.HashSet<>())
                                .add(assignment.getSecurityId());

        return new ClassificationCoverage(held.size(), dimensions,
                        statusSecurities.entrySet().stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,
                                        entry -> entry.getValue().size(), (left, right) -> left, java.util.LinkedHashMap::new)),
                        providerSecurities.entrySet().stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,
                                        entry -> entry.getValue().size(), (left, right) -> left, java.util.LinkedHashMap::new)));
    }

    private org.jooq.Condition currentHoldingCondition(UUID workspaceId)
    {
        return SECURITIES.ID.in(database.select(TRANSACTION_LEGS.SECURITY_ID)
                        .from(TRANSACTION_LEGS).where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId))
                        .and(TRANSACTION_LEGS.LEG_KIND.eq("PORTFOLIO")) //$NON-NLS-1$
                        .and(TRANSACTION_LEGS.TRANSACTION_TIME.le(LocalDate.now(clock).atTime(LocalTime.MAX)))
                        .and(TRANSACTION_LEGS.SECURITY_ID.isNotNull())
                        .and(TRANSACTION_LEGS.PP_TRANSACTION_TYPE.in("BUY", "SELL", "DELIVERY_INBOUND", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                                        "DELIVERY_OUTBOUND", "TRANSFER_IN", "TRANSFER_OUT")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        .groupBy(TRANSACTION_LEGS.SECURITY_ID)
                        .having(DSL.sum(DSL.when(TRANSACTION_LEGS.PP_TRANSACTION_TYPE.in("BUY", "DELIVERY_INBOUND", //$NON-NLS-1$ //$NON-NLS-2$
                                        "TRANSFER_IN"), TRANSACTION_LEGS.SHARES_SCALED) //$NON-NLS-1$
                                        .otherwise(TRANSACTION_LEGS.SHARES_SCALED.neg())).ne(BigDecimal.ZERO)));
    }

    private UUID resolveSecurityId(UUID workspaceId, UUID suppliedId)
    {
        UUID resolved = database.select(SECURITIES.ID).from(SECURITIES)
                        .where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITIES.ID.eq(suppliedId).or(SECURITIES.PP_EXTERNAL_ID.eq(suppliedId.toString())))
                        .fetchOne(SECURITIES.ID);
        if (resolved == null)
            throw new ResourceNotFoundException("Security not found: " + suppliedId); //$NON-NLS-1$
        return resolved;
    }

    private void replaceAutoAssignments(UUID workspaceId, UUID securityId, UUID taxonomyId, AutomaticTaxonomy taxonomy,
                    StoredProposal proposal)
    {
        replaceAssignments(workspaceId, securityId, taxonomyId, taxonomy, proposal, "AUTO"); //$NON-NLS-1$
    }

    private void replaceAssignments(UUID workspaceId, UUID securityId, UUID taxonomyId, AutomaticTaxonomy taxonomy,
                    StoredProposal proposal, String managementMode)
    {
        boolean automatic = "AUTO".equals(managementMode); //$NON-NLS-1$
        // Validate before deleting anything, including persisted proposals made by
        // older normalization versions. The surrounding transaction/workspace lock
        // makes replacement atomic and serializes concurrent refreshes.
        long total = proposal.assignments().values().stream().mapToLong(Integer::longValue).sum();
        if (!Integer.valueOf(ClassificationNormalization.VERSION).equals(proposal.normalizationVersion())
                        || proposal.assignments().isEmpty() || total <= 0 || total > Classification.ONE_HUNDRED_PERCENT
                        || proposal.assignments().values().stream().anyMatch(weight -> weight <= 0 || weight > Classification.ONE_HUNDRED_PERCENT))
            throw new IllegalArgumentException("Invalid or outdated automatic classification proposal; refresh provider data before applying");
        var dimension = CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID.in(database.select(CLASSIFICATIONS.ID)
                        .from(CLASSIFICATIONS).where(CLASSIFICATIONS.TAXONOMY_ID.eq(taxonomyId)));
        if (automatic && database.fetchExists(CLASSIFICATION_ASSIGNMENTS, CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId)
                        .and(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.eq(securityId)).and(dimension)
                        .and(CLASSIFICATION_ASSIGNMENTS.SOURCE_TYPE.ne("AUTO"))))
            throw new IllegalArgumentException("Manual assignments must be explicitly switched to AUTO before automatic replacement");
        database.deleteFrom(CLASSIFICATION_ASSIGNMENTS).where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId))
                        .and(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.eq(securityId))
                        .and(dimension).execute();
        for (var assignment : proposal.assignments().entrySet())
        {
            UUID classificationId = taxonomies.ensureClassification(workspaceId, taxonomyId, taxonomy, assignment.getKey());
            insertAssignment(workspaceId, securityId, classificationId, assignment.getValue(), managementMode, proposal);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        database.update(SECURITY_CLASSIFICATION_STATES).set(SECURITY_CLASSIFICATION_STATES.MANAGEMENT_MODE, managementMode)
                        .set(SECURITY_CLASSIFICATION_STATES.STATUS,
                        proposal.warnings().isEmpty() ? "CURRENT" : "PARTIAL") //$NON-NLS-1$ //$NON-NLS-2$
                        .set(SECURITY_CLASSIFICATION_STATES.PROVIDER, proposal.provider())
                        .set(SECURITY_CLASSIFICATION_STATES.PROVIDER_KEY, proposal.providerKey())
                        .set(SECURITY_CLASSIFICATION_STATES.PROVIDER_VERSION, proposal.providerVersion())
                        .set(SECURITY_CLASSIFICATION_STATES.PROVIDER_QUALITY, proposal.providerQuality())
                        .set(SECURITY_CLASSIFICATION_STATES.EXPOSURE_BASIS, proposal.exposureBasis())
                        .set(SECURITY_CLASSIFICATION_STATES.NORMALIZATION_VERSION, proposal.normalizationVersion())
                        .set(SECURITY_CLASSIFICATION_STATES.AS_OF_DATE, proposal.asOfDate())
                        .set(SECURITY_CLASSIFICATION_STATES.LAST_ATTEMPT_AT, now)
                        .set(SECURITY_CLASSIFICATION_STATES.LAST_SUCCESS_AT, now)
                        .set(SECURITY_CLASSIFICATION_STATES.MESSAGE, String.join("; ", proposal.warnings())) //$NON-NLS-1$
                        .set(SECURITY_CLASSIFICATION_STATES.PROPOSAL, (JSONB) null)
                        .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(securityId))
                        .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(taxonomyId)).execute();
    }

    private void insertAssignment(UUID workspaceId, UUID securityId, UUID classificationId, int weight,
                    String source, StoredProposal proposal)
    {
        Integer maximumRank = database.select(org.jooq.impl.DSL.max(CLASSIFICATION_ASSIGNMENTS.RANK))
                        .from(CLASSIFICATION_ASSIGNMENTS).where(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID.eq(classificationId))
                        .fetchOne(0, Integer.class);
        int rank = maximumRank == null ? 0 : maximumRank + 1;
        var insert = database.insertInto(CLASSIFICATION_ASSIGNMENTS).set(CLASSIFICATION_ASSIGNMENTS.ID, UUID.randomUUID())
                        .set(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID, workspaceId)
                        .set(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID, classificationId)
                        .set(CLASSIFICATION_ASSIGNMENTS.TARGET_KIND, "SECURITY").set(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID, securityId) //$NON-NLS-1$
                        .set(CLASSIFICATION_ASSIGNMENTS.WEIGHT_SCALED, weight).set(CLASSIFICATION_ASSIGNMENTS.RANK, rank)
                        .set(CLASSIFICATION_ASSIGNMENTS.PP_RANK, rank).set(CLASSIFICATION_ASSIGNMENTS.SOURCE_TYPE, source);
        if (proposal != null)
            insert.set(CLASSIFICATION_ASSIGNMENTS.PROVIDER, proposal.provider())
                            .set(CLASSIFICATION_ASSIGNMENTS.PROVIDER_KEY, proposal.providerKey())
                            .set(CLASSIFICATION_ASSIGNMENTS.PROVIDER_QUALITY, proposal.providerQuality())
                            .set(CLASSIFICATION_ASSIGNMENTS.EXPOSURE_BASIS, proposal.exposureBasis())
                            .set(CLASSIFICATION_ASSIGNMENTS.PROVIDER_VERSION, proposal.providerVersion())
                            .set(CLASSIFICATION_ASSIGNMENTS.NORMALIZATION_VERSION, proposal.normalizationVersion())
                            .set(CLASSIFICATION_ASSIGNMENTS.AS_OF_DATE, proposal.asOfDate())
                            .set(CLASSIFICATION_ASSIGNMENTS.LAST_REFRESHED_AT, OffsetDateTime.now(clock));
        insert.execute();
    }

    private List<ClassificationWeight> assignmentDetails(UUID workspaceId, UUID securityId, UUID taxonomyId)
    {
        return database.select(CLASSIFICATIONS.PP_EXTERNAL_ID, CLASSIFICATIONS.NAME, CLASSIFICATION_ASSIGNMENTS.WEIGHT_SCALED)
                        .from(CLASSIFICATION_ASSIGNMENTS).join(CLASSIFICATIONS)
                        .on(CLASSIFICATIONS.ID.eq(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID))
                        .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId))
                        .and(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.eq(securityId))
                        .and(CLASSIFICATIONS.TAXONOMY_ID.eq(taxonomyId)).orderBy(CLASSIFICATION_ASSIGNMENTS.RANK)
                        .fetch(row -> new ClassificationWeight(row.value1(), row.value2(), percent(row.value3())));
    }

    private name.abuchen.portfolio.headless.db.tables.records.TaxonomiesRecord requiredTaxonomy(UUID workspaceId, String key)
    {
        var taxonomy = database.selectFrom(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(workspaceId))
                        .and(TAXONOMIES.MANAGED_KEY.eq(key)).fetchOne();
        if (taxonomy == null) throw new ResourceNotFoundException("Automatic taxonomy not found: " + key); //$NON-NLS-1$
        return taxonomy;
    }

    private static AutomaticTaxonomy automatic(String key)
    {
        return java.util.Arrays.stream(AutomaticTaxonomy.values()).filter(value -> value.key.equals(key)).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Unknown automatic taxonomy: " + key)); //$NON-NLS-1$
    }

    private ClassificationSecurity classificationSecurity(name.abuchen.portfolio.headless.db.tables.records.SecuritiesRecord row)
    { return new ClassificationSecurity(row.getId(), row.getName(), row.getIsin(), row.getTickerSymbol(), row.getWkn()); }
    private static int scaled(BigDecimal value) { return value.movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact(); }
    private static BigDecimal percent(int value) { return BigDecimal.valueOf(value).movePointLeft(2); }
    private String write(StoredProposal value) { try { return json.writeValueAsString(value); } catch (JsonProcessingException e) { throw new IllegalStateException(e); } }
    private StoredProposal read(JSONB value) { try { return json.readValue(value.data(), StoredProposal.class); } catch (JsonProcessingException e) { throw new IllegalStateException("Malformed classification proposal", e); } }
    private static String safe(String value) { if (value == null) return null; String clean = value.replaceAll("[\\r\\n]", " "); return clean.length() <= 1000 ? clean : clean.substring(0, 1000); } //$NON-NLS-1$ //$NON-NLS-2$
}
