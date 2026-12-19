package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.ClassificationAssignments.CLASSIFICATION_ASSIGNMENTS;
import static name.abuchen.portfolio.headless.db.tables.Classifications.CLASSIFICATIONS;
import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;
import static name.abuchen.portfolio.headless.db.tables.SecurityClassificationStates.SECURITY_CLASSIFICATION_STATES;
import static name.abuchen.portfolio.headless.db.tables.SecurityPrices.SECURITY_PRICES;
import static name.abuchen.portfolio.headless.db.tables.SecurityProperties.SECURITY_PROPERTIES;
import static name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES;
import static name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import name.abuchen.portfolio.headless.db.tables.records.SecuritiesRecord;
import name.abuchen.portfolio.money.Values;

/** Explicit consolidation; never invoked by an ordinary metadata PATCH. */
@Service
class SecurityMergeService
{
    private final DSLContext database;
    private final WorkspaceService workspaces;
    private final WorkspaceRevisionService revisions;
    private final ObjectMapper json;
    private final ClassificationPersistenceService classifications;

    SecurityMergeService(DSLContext database, WorkspaceService workspaces, WorkspaceRevisionService revisions, ObjectMapper json, ClassificationPersistenceService classifications)
    {
        this.database = database;
        this.workspaces = workspaces;
        this.revisions = revisions;
        this.json = json;
        this.classifications = classifications;
    }

    record SecurityOption(String id, String name, String isin, String tickerSymbol, String currency) {}
    record Request(String otherSecurityId, BigDecimal ratio, String pricePreference, String classificationPreference) {}
    record Preview(long dataVersion, Request request, SecurityOption current, SecurityOption other,
                    int movedTransactions, int adjustedTransactions, int currentPrices, int otherPrices,
                    int overlappingPrices, List<String> overlappingTaxonomies, int conflictingProperties,
                    BigDecimal currentShares, BigDecimal otherShares, BigDecimal mergedShares) {}
    record Result(long dataVersion, String securityId, UUID auditId) {}

    @Transactional
    List<SecurityOption> options(UUID workspaceId, String securityId)
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        revisions.lock(workspaceId);
        var current = security(workspaceId, securityId);
        return database.selectFrom(SECURITIES).where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITIES.ID.ne(current.getId())).orderBy(SECURITIES.NAME, SECURITIES.ISIN)
                        .fetch(SecurityMergeService::option);
    }

    @Transactional
    Preview preview(UUID workspaceId, String securityId, Request request)
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        return validate(workspaceId, securityId, request, revisions.lock(workspaceId));
    }

    @Transactional
    Result merge(UUID workspaceId, String securityId, long expectedDataVersion, Request request)
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        revisions.validateExpected(workspaceId, expectedDataVersion);
        validate(workspaceId, securityId, request, expectedDataVersion);
        var current = security(workspaceId, securityId);
        var other = security(workspaceId, request.otherSecurityId());
        UUID audit = backup(workspaceId, current, other, request);
        boolean adjust = request.ratio().compareTo(BigDecimal.ONE) != 0;
        if (adjust)
            for (var leg : database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.SECURITY_ID.eq(current.getId())))
                database.update(TRANSACTION_LEGS)
                                .set(TRANSACTION_LEGS.SHARES_SCALED, adjustedShares(leg.getSharesScaled(), request.ratio()))
                                .where(TRANSACTION_LEGS.ID.eq(leg.getId())).execute();
        database.update(TRANSACTION_LEGS).set(TRANSACTION_LEGS.SECURITY_ID, current.getId())
                        .where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId)).and(TRANSACTION_LEGS.SECURITY_ID.eq(other.getId())).execute();
        if (adjust)
            for (var price : database.selectFrom(SECURITY_PRICES).where(SECURITY_PRICES.SECURITY_ID.eq(current.getId())))
                database.update(SECURITY_PRICES).set(SECURITY_PRICES.PRICE_SCALED, adjustedPrice(price.getPriceScaled(), request.ratio()))
                                .set(SECURITY_PRICES.HIGH_SCALED, adjustedPrice(price.getHighScaled(), request.ratio()))
                                .set(SECURITY_PRICES.LOW_SCALED, adjustedPrice(price.getLowScaled(), request.ratio()))
                                .where(SECURITY_PRICES.ID.eq(price.getId())).execute();
        for (var price : database.selectFrom(SECURITY_PRICES).where(SECURITY_PRICES.SECURITY_ID.eq(other.getId())))
        {
            var existing = database.selectFrom(SECURITY_PRICES).where(SECURITY_PRICES.SECURITY_ID.eq(current.getId()))
                            .and(SECURITY_PRICES.PRICE_DATE.eq(price.getPriceDate())).and(SECURITY_PRICES.PRICE_KIND.eq(price.getPriceKind())).fetchOne();
            if (existing != null)
            {
                if ("CURRENT".equals(request.pricePreference()))
                {
                    database.deleteFrom(SECURITY_PRICES).where(SECURITY_PRICES.ID.eq(price.getId())).execute();
                    continue;
                }
                database.deleteFrom(SECURITY_PRICES).where(SECURITY_PRICES.ID.eq(existing.getId())).execute();
            }
            database.update(SECURITY_PRICES).set(SECURITY_PRICES.SECURITY_ID, current.getId())
                            .where(SECURITY_PRICES.ID.eq(price.getId())).execute();
        }
        mergeClassifications(workspaceId, current.getId(), other.getId(), request.classificationPreference());
        mergeProperties(current.getId(), other.getId());
        // The selected current row and its PP identity survive; the selected other supplies current master data/feed settings.
        database.update(SECURITIES).set(SECURITIES.NAME, other.getName()).set(SECURITIES.ISIN, other.getIsin())
                        .set(SECURITIES.WKN, other.getWkn()).set(SECURITIES.TICKER_SYMBOL, other.getTickerSymbol())
                        .set(SECURITIES.CALENDAR, other.getCalendar()).set(SECURITIES.RETIRED, false)
                        .set(SECURITIES.ONLINE_ID, other.getOnlineId()).set(SECURITIES.TARGET_CURRENCY_CODE, other.getTargetCurrencyCode())
                        .set(SECURITIES.HISTORICAL_FEED_ID, other.getHistoricalFeedId())
                        .set(SECURITIES.HISTORICAL_FEED_URL, other.getHistoricalFeedUrl())
                        .set(SECURITIES.LATEST_FEED_ID, other.getLatestFeedId()).set(SECURITIES.LATEST_FEED_URL, other.getLatestFeedUrl())
                        .set(SECURITIES.NOTE, combinedNotes(current.getNote(), other.getNote()))
                        .where(SECURITIES.ID.eq(current.getId())).execute();
        database.deleteFrom(SECURITIES).where(SECURITIES.ID.eq(other.getId())).and(SECURITIES.WORKSPACE_ID.eq(workspaceId)).execute();
        classifications.ensureEligibility(workspaceId);
        return new Result(revisions.advance(workspaceId), current.getPpExternalId(), audit);
    }

    private Preview validate(UUID workspaceId, String securityId, Request request, long version)
    {
        var current = security(workspaceId, securityId);
        if (request == null || request.otherSecurityId() == null || request.ratio() == null
                        || request.ratio().signum() <= 0 || request.ratio().compareTo(new BigDecimal("1000000")) > 0
                        || request.ratio().stripTrailingZeros().scale() > 8)
            throw new IllegalArgumentException("Choose a security and a positive exchange ratio with at most 8 decimal places (maximum 1000000)");
        if (!("CURRENT".equals(request.pricePreference()) || "OTHER".equals(request.pricePreference()))
                        || !("CURRENT".equals(request.classificationPreference()) || "OTHER".equals(request.classificationPreference())))
            throw new IllegalArgumentException("Choose which prices and classifications to keep when both securities have them");
        var other = security(workspaceId, request.otherSecurityId());
        if (current.getId().equals(other.getId())) throw new IllegalArgumentException("Choose two different securities");
        if (!current.getCurrencyCode().equals(other.getCurrencyCode()))
            throw new IllegalArgumentException("Only securities with the same currency can be merged");
        if (other.getIsin() != null && database.fetchExists(SECURITIES, SECURITIES.WORKSPACE_ID.eq(workspaceId)
                        .and(SECURITIES.ID.notIn(current.getId(), other.getId())).and(SECURITIES.ISIN.equalIgnoreCase(other.getIsin()))))
            throw new IllegalArgumentException("A third security uses the new ISIN. Resolve that duplicate first");
        var currentLegs = database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.SECURITY_ID.eq(current.getId())).fetch();
        var otherLegs = database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.SECURITY_ID.eq(other.getId())).fetch();
        // Do not silently combine cash/security or portfolio transfer counterparts into a fictitious cross entry.
        var sharedEvents = currentLegs.stream().map(row -> row.getEventId()).collect(java.util.stream.Collectors.toSet());
        if (otherLegs.stream().anyMatch(row -> sharedEvents.contains(row.getEventId())))
            throw new IllegalArgumentException("The securities share a transaction event and cannot be merged safely");
        long currentShares = 0, otherShares = 0;
        for (var leg : currentLegs)
        {
            long adjusted = adjustedShares(leg.getSharesScaled(), request.ratio());
            if ("PORTFOLIO".equals(leg.getLegKind())) currentShares = Math.addExact(currentShares, signed(leg.getPpTransactionType(), adjusted));
        }
        for (var leg : otherLegs)
            if ("PORTFOLIO".equals(leg.getLegKind())) otherShares = Math.addExact(otherShares, signed(leg.getPpTransactionType(), leg.getSharesScaled()));
        var prices = database.selectFrom(SECURITY_PRICES).where(SECURITY_PRICES.SECURITY_ID.eq(current.getId())).fetch();
        var otherPrices = database.selectFrom(SECURITY_PRICES).where(SECURITY_PRICES.SECURITY_ID.eq(other.getId())).fetch();
        for (var price : prices)
        {
            adjustedPrice(price.getPriceScaled(), request.ratio());
            adjustedPrice(price.getHighScaled(), request.ratio());
            adjustedPrice(price.getLowScaled(), request.ratio());
        }
        var dates = prices.stream().map(row -> row.getPriceDate() + ":" + row.getPriceKind()).collect(java.util.stream.Collectors.toSet());
        int overlaps = (int) otherPrices.stream().filter(row -> dates.contains(row.getPriceDate() + ":" + row.getPriceKind())).count();
        List<String> taxonomies = new ArrayList<>();
        for (var taxonomy : database.selectFrom(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(workspaceId)))
            if (hasClassification(current.getId(), taxonomy.getId()) && hasClassification(other.getId(), taxonomy.getId()))
                taxonomies.add(taxonomy.getName());
        var properties = database.selectFrom(SECURITY_PROPERTIES).where(SECURITY_PROPERTIES.SECURITY_ID.eq(current.getId())).fetch();
        var otherProperties = database.selectFrom(SECURITY_PROPERTIES).where(SECURITY_PROPERTIES.SECURITY_ID.eq(other.getId())).fetch();
        int propertyConflicts = (int) properties.stream().filter(a -> otherProperties.stream().anyMatch(b ->
                        a.getPropertyType().equals(b.getPropertyType()) && a.getPropertyName().equals(b.getPropertyName())
                                        && !a.getPropertyValue().equals(b.getPropertyValue()))).count();
        return new Preview(version, request, option(current), option(other), otherLegs.size(),
                        request.ratio().compareTo(BigDecimal.ONE) == 0 ? 0 : currentLegs.size(), prices.size(), otherPrices.size(),
                        overlaps, List.copyOf(taxonomies), propertyConflicts,
                        BigDecimal.valueOf(currentShares, Values.Share.precision()).divide(request.ratio()),
                        BigDecimal.valueOf(otherShares, Values.Share.precision()),
                        BigDecimal.valueOf(Math.addExact(currentShares, otherShares), Values.Share.precision()));
    }

    private boolean hasClassification(UUID security, UUID taxonomy)
    {
        return database.fetchExists(CLASSIFICATION_ASSIGNMENTS, CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.eq(security)
                        .and(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID.in(database.select(CLASSIFICATIONS.ID)
                                        .from(CLASSIFICATIONS).where(CLASSIFICATIONS.TAXONOMY_ID.eq(taxonomy)))))
                        || database.fetchExists(SECURITY_CLASSIFICATION_STATES, SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(security)
                                        .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(taxonomy))
                                        .and(SECURITY_CLASSIFICATION_STATES.MANAGEMENT_MODE.eq("MANUAL")));
    }

    private void mergeClassifications(UUID workspaceId, UUID current, UUID other, String preference)
    {
        for (var taxonomy : database.selectFrom(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(workspaceId)))
        {
            boolean currentHas = hasClassification(current, taxonomy.getId());
            boolean otherHas = hasClassification(other, taxonomy.getId());
            boolean useOther = otherHas && (!currentHas || "OTHER".equals(preference));
            UUID discarded = useOther ? current : other;
            database.deleteFrom(CLASSIFICATION_ASSIGNMENTS).where(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.eq(discarded))
                            .and(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID.in(database.select(CLASSIFICATIONS.ID)
                                            .from(CLASSIFICATIONS).where(CLASSIFICATIONS.TAXONOMY_ID.eq(taxonomy.getId())))).execute();
            if (useOther)
                database.update(CLASSIFICATION_ASSIGNMENTS).set(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID, current)
                                .where(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.eq(other))
                                .and(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID.in(database.select(CLASSIFICATIONS.ID)
                                                .from(CLASSIFICATIONS).where(CLASSIFICATIONS.TAXONOMY_ID.eq(taxonomy.getId())))).execute();
            var currentState = database.selectFrom(SECURITY_CLASSIFICATION_STATES)
                            .where(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(current))
                            .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(taxonomy.getId())).fetchOne();
            var otherState = database.selectFrom(SECURITY_CLASSIFICATION_STATES)
                            .where(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(other))
                            .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(taxonomy.getId())).fetchOne();
            if (useOther || currentState == null && !currentHas)
            {
                if (currentState != null) database.deleteFrom(SECURITY_CLASSIFICATION_STATES)
                                .where(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(current))
                                .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(taxonomy.getId())).execute();
                if (otherState != null) database.update(SECURITY_CLASSIFICATION_STATES)
                                .set(SECURITY_CLASSIFICATION_STATES.SECURITY_ID, current)
                                .where(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(other))
                                .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(taxonomy.getId())).execute();
            }
        }
        database.update(SECURITY_CLASSIFICATION_STATES).set(SECURITY_CLASSIFICATION_STATES.STATUS, "STALE")
                        .setNull(SECURITY_CLASSIFICATION_STATES.PROPOSAL).setNull(SECURITY_CLASSIFICATION_STATES.IDENTIFIER_FINGERPRINT)
                        .set(SECURITY_CLASSIFICATION_STATES.MESSAGE, "Securities merged; refresh classification")
                        .where(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(current))
                        .and(SECURITY_CLASSIFICATION_STATES.MANAGEMENT_MODE.eq("AUTO")).execute();
    }

    private void mergeProperties(UUID current, UUID other)
    {
        int rank = database.select(DSL.coalesce(DSL.max(SECURITY_PROPERTIES.RANK), -1)).from(SECURITY_PROPERTIES)
                        .where(SECURITY_PROPERTIES.SECURITY_ID.eq(current)).fetchSingle(0, Integer.class) + 1;
        for (var property : database.selectFrom(SECURITY_PROPERTIES).where(SECURITY_PROPERTIES.SECURITY_ID.eq(other)))
        {
            var existing = database.selectFrom(SECURITY_PROPERTIES).where(SECURITY_PROPERTIES.SECURITY_ID.eq(current))
                            .and(SECURITY_PROPERTIES.PROPERTY_TYPE.eq(property.getPropertyType()))
                            .and(SECURITY_PROPERTIES.PROPERTY_NAME.eq(property.getPropertyName())).fetchOne();
            if (existing != null)
            {
                database.update(SECURITY_PROPERTIES).set(SECURITY_PROPERTIES.PROPERTY_VALUE, property.getPropertyValue())
                                .where(SECURITY_PROPERTIES.ID.eq(existing.getId())).execute();
                database.deleteFrom(SECURITY_PROPERTIES).where(SECURITY_PROPERTIES.ID.eq(property.getId())).execute();
            }
            else database.update(SECURITY_PROPERTIES).set(SECURITY_PROPERTIES.SECURITY_ID, current).set(SECURITY_PROPERTIES.RANK, rank++)
                            .where(SECURITY_PROPERTIES.ID.eq(property.getId())).execute();
        }
    }

    private UUID backup(UUID workspaceId, SecuritiesRecord current, SecuritiesRecord other, Request request)
    {
        UUID id = UUID.randomUUID();
        var ids = Set.of(current.getId(), other.getId());
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("request", request);
        snapshot.put("securities", database.selectFrom(SECURITIES).where(SECURITIES.ID.in(ids)).fetchMaps());
        for (String table : List.of("transaction_legs", "security_prices", "security_properties", "classification_assignments", "security_classification_states"))
            snapshot.put(table, database.selectFrom(DSL.table(DSL.name(table))).where(DSL.field(DSL.name("security_id"), UUID.class).in(ids)).fetchMaps());
        try
        {
            for (var entry : snapshot.entrySet())
                if (entry.getValue() instanceof List<?> rows)
                    for (Object value : rows)
                        if (value instanceof Map<?, ?> row)
                        {
                            @SuppressWarnings("unchecked")
                            var fields = (Map<String, Object>) row;
                            for (var field : fields.entrySet())
                                if (field.getValue() instanceof JSONB data)
                                    field.setValue(json.readTree(data.data()));
                        }
            database.insertInto(DSL.table(DSL.name("security_merge_audit")))
                            .columns(DSL.field("id"), DSL.field("workspace_id"), DSL.field("surviving_security_id"), DSL.field("snapshot"))
                            .values(id, workspaceId, current.getId(), JSONB.valueOf(json.writeValueAsString(snapshot))).execute();
        }
        catch (JsonProcessingException e) { throw new IllegalStateException("Could not preserve the original merge data", e); }
        return id;
    }

    private SecuritiesRecord security(UUID workspaceId, String externalId)
    {
        var row = database.selectFrom(SECURITIES).where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITIES.PP_EXTERNAL_ID.eq(externalId)).fetchOne();
        if (row == null) throw new ResourceNotFoundException("Security not found: " + externalId);
        return row;
    }

    private static SecurityOption option(SecuritiesRecord row)
    { return new SecurityOption(row.getPpExternalId(), row.getName(), row.getIsin(), row.getTickerSymbol(), row.getCurrencyCode()); }
    private static long adjustedShares(long shares, BigDecimal ratio)
    {
        try { return BigDecimal.valueOf(shares).multiply(ratio).longValueExact(); }
        catch (ArithmeticException e) { throw new IllegalArgumentException("The ratio would require fractional shares beyond 8 decimal places or exceed the supported range"); }
    }
    private static Long adjustedPrice(Long price, BigDecimal ratio)
    {
        if (price == null) return null;
        try
        {
            long result = BigDecimal.valueOf(price).divide(ratio, 0, RoundingMode.HALF_UP).longValueExact();
            if (price > 0 && result <= 0) throw new ArithmeticException();
            return result;
        }
        catch (ArithmeticException e) { throw new IllegalArgumentException("The ratio would produce an unsupported price"); }
    }
    private static long signed(String type, long shares)
    {
        return switch (type)
        {
            case "BUY", "DELIVERY_INBOUND", "TRANSFER_IN" -> shares;
            case "SELL", "DELIVERY_OUTBOUND", "TRANSFER_OUT" -> -shares;
            default -> throw new IllegalArgumentException("Unsupported portfolio transaction type: " + type);
        };
    }
    private static String combinedNotes(String first, String second)
    {
        if (first == null || first.isBlank()) return second;
        if (second == null || second.isBlank() || Objects.equals(first, second)) return first;
        return first + "\n" + second;
    }
}
