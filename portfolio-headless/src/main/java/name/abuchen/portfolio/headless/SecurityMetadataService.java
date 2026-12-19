package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;
import static name.abuchen.portfolio.headless.db.tables.SecurityClassificationStates.SECURITY_CLASSIFICATION_STATES;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import name.abuchen.portfolio.util.Isin;

@Service
class SecurityMetadataService
{
    private final DSLContext database;
    private final WorkspaceService workspaces;
    private final WorkspaceRevisionService revisions;
    private final SecurityIdentityResolver securityIdentities;

    SecurityMetadataService(DSLContext database, WorkspaceService workspaces, WorkspaceRevisionService revisions,
                    SecurityIdentityResolver securityIdentities)
    {
        this.database = database;
        this.workspaces = workspaces;
        this.revisions = revisions;
        this.securityIdentities = securityIdentities;
    }

    record Metadata(String name, String isin, String tickerSymbol, String wkn, long dataVersion,
                    boolean quoteRefreshPaused, String quotePauseReason, LocalDate quotePauseReviewOn) {}

    private PauseSettings pauseSettings(UUID securityId)
    {
        return database.select(QuoteRefreshPause.PAUSED, QuoteRefreshPause.REASON, QuoteRefreshPause.REVIEW_ON)
                        .from(SECURITIES).where(SECURITIES.ID.eq(securityId))
                        .fetchSingle(row -> new PauseSettings(row.value1(), row.value2(), row.value3()));
    }

    private record PauseSettings(boolean paused, String reason, LocalDate reviewOn) {}

    @Transactional
    Metadata get(UUID workspaceId, String securityId)
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        long version = revisions.lock(workspaceId);
        var row = securityIdentities.resolve(workspaceId, securityId);
        var pause = pauseSettings(row.getId());
        return new Metadata(row.getName(), row.getIsin(), row.getTickerSymbol(), row.getWkn(), version,
                        pause.paused(), pause.reason(), pause.reviewOn());
    }

    @Transactional
    Metadata update(UUID workspaceId, String securityId, long expectedDataVersion, Map<String, Object> fields)
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        revisions.validateExpected(workspaceId, expectedDataVersion);
        var row = securityIdentities.resolve(workspaceId, securityId);
        if (fields == null || !Set.of("name", "isin", "tickerSymbol", "wkn", "quoteRefreshPaused",
                        "quotePauseReason", "quotePauseReviewOn").containsAll(fields.keySet()))
            throw new IllegalArgumentException("Unknown security metadata field");
        String name = field(fields, "name", row.getName(), 500);
        String isin = field(fields, "isin", row.getIsin(), 32);
        String ticker = field(fields, "tickerSymbol", row.getTickerSymbol(), 100);
        String wkn = field(fields, "wkn", row.getWkn(), 32);
        if (name == null)
            throw new IllegalArgumentException("Name must not be empty");
        if (fields.containsKey("isin") && isin != null)
        {
            isin = isin.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
            if (!isin.matches(Isin.PATTERN) || !Isin.isValid(isin))
                throw new IllegalArgumentException("ISIN must have a valid 12-character structure and check digit");
        }
        boolean isinChanged = !Objects.equals(isin, row.getIsin());
        boolean identifiersChanged = isinChanged || !Objects.equals(ticker, row.getTickerSymbol())
                        || !Objects.equals(wkn, row.getWkn());
        // Match normalized imported identifiers too; the workspace lock serializes competing edits.
        var normalizedStoredIsin = DSL.upper(DSL.field("regexp_replace({0}, {1}, {2}, {3})", String.class,
                        SECURITIES.ISIN, DSL.val("\\s+"), DSL.val(""), DSL.val("g")));
        if (isinChanged && isin != null)
        {
            var duplicate = database.selectFrom(SECURITIES)
                            .where(SECURITIES.WORKSPACE_ID.eq(workspaceId)).and(SECURITIES.ID.ne(row.getId()))
                            .and(normalizedStoredIsin.eq(isin)).orderBy(SECURITIES.RANK).limit(1).fetchOne();
            if (duplicate != null)
                throw new DuplicateSecurityIdentifierException(duplicate.getPpExternalId(), duplicate.getName());
        }
        var previousPause = pauseSettings(row.getId());
        var pause = updatedPause(fields, previousPause);
        boolean changed = identifiersChanged || !Objects.equals(name, row.getName()) || !pause.equals(previousPause);
        if (changed)
        {
            database.update(SECURITIES).set(SECURITIES.NAME, name).set(SECURITIES.ISIN, isin)
                            .set(SECURITIES.TICKER_SYMBOL, ticker).set(SECURITIES.WKN, wkn)
                            .set(QuoteRefreshPause.PAUSED, pause.paused()).set(QuoteRefreshPause.REASON, pause.reason())
                            .set(QuoteRefreshPause.REVIEW_ON, pause.reviewOn())
                            .where(SECURITIES.WORKSPACE_ID.eq(workspaceId)).and(SECURITIES.ID.eq(row.getId())).execute();
            if (identifiersChanged)
                database.update(SECURITY_CLASSIFICATION_STATES)
                                .set(SECURITY_CLASSIFICATION_STATES.STATUS, "STALE")
                                .setNull(SECURITY_CLASSIFICATION_STATES.IDENTIFIER_FINGERPRINT)
                                .setNull(SECURITY_CLASSIFICATION_STATES.PROPOSAL)
                                .set(SECURITY_CLASSIFICATION_STATES.MESSAGE, "Security identifiers changed; refresh classification")
                                .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId))
                                .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(row.getId()))
                                .and(SECURITY_CLASSIFICATION_STATES.MANAGEMENT_MODE.eq("AUTO")).execute();
        }
        return new Metadata(name, isin, ticker, wkn, changed ? revisions.advance(workspaceId) : expectedDataVersion,
                        pause.paused(), pause.reason(), pause.reviewOn());
    }

    @SuppressWarnings("nls")
    private static PauseSettings updatedPause(Map<String, Object> fields, PauseSettings current)
    {
        Object paused = fields.getOrDefault("quoteRefreshPaused", current.paused());
        if (!(paused instanceof Boolean flag))
            throw new IllegalArgumentException("quoteRefreshPaused must be a boolean");
        if (!flag)
            return new PauseSettings(false, null, null);
        String reason = field(fields, "quotePauseReason", current.reason(), 500);
        String date = field(fields, "quotePauseReviewOn",
                        current.reviewOn() == null ? null : current.reviewOn().toString(), 10);
        try
        {
            return new PauseSettings(true, reason, date == null ? null : LocalDate.parse(date));
        }
        catch (DateTimeParseException e)
        {
            throw new IllegalArgumentException("quotePauseReviewOn must be an ISO date", e);
        }
    }

    private static String field(Map<String, Object> fields, String key, String current, int maxLength)
    {
        if (!fields.containsKey(key))
            return current;
        Object value = fields.get(key);
        if (value != null && !(value instanceof String))
            throw new IllegalArgumentException(key + " must be text or null");
        String text = value == null ? null : ((String) value).strip();
        if (text != null && text.length() > maxLength)
            throw new IllegalArgumentException(key + " must be at most " + maxLength + " characters");
        return text == null || text.isEmpty() ? null : text;
    }
}
