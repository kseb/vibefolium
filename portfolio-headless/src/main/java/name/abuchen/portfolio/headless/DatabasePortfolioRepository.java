package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Accounts.ACCOUNTS;
import static name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;
import static name.abuchen.portfolio.headless.db.tables.InvestmentPortfolios.INVESTMENT_PORTFOLIOS;
import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;
import static name.abuchen.portfolio.headless.db.tables.SecurityPrices.SECURITY_PRICES;
import static name.abuchen.portfolio.headless.db.tables.SecurityProperties.SECURITY_PROPERTIES;
import static name.abuchen.portfolio.headless.db.tables.SecurityClassificationStates.SECURITY_CLASSIFICATION_STATES;
import static name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;
import static name.abuchen.portfolio.headless.db.tables.TransactionUnits.TRANSACTION_UNITS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES;
import static name.abuchen.portfolio.headless.db.tables.Classifications.CLASSIFICATIONS;
import static name.abuchen.portfolio.headless.db.tables.ClassificationAssignments.CLASSIFICATION_ASSIGNMENTS;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.jooq.DSLContext;
import org.jooq.Condition;
import org.jooq.Record;
import org.jooq.Result;
import org.jooq.TableField;
import org.springframework.stereotype.Repository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

import name.abuchen.portfolio.headless.ApiDtos.AccountInfo;
import name.abuchen.portfolio.headless.ApiDtos.ClientInfo;
import name.abuchen.portfolio.headless.ApiDtos.DatabaseImportReport;
import name.abuchen.portfolio.headless.ApiDtos.MigrationArea;
import name.abuchen.portfolio.headless.ApiDtos.PortfolioInfo;
import name.abuchen.portfolio.headless.ApiDtos.PriceValue;
import name.abuchen.portfolio.headless.ApiDtos.SecurityInfo;
import name.abuchen.portfolio.headless.ApiDtos.StoredSecurityPrice;
import name.abuchen.portfolio.headless.ApiDtos.TransactionImportReport;
import name.abuchen.portfolio.headless.ApiDtos.TaxonomyImportReport;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransferEntry;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.LatestSecurityPrice;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.PortfolioTransferEntry;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.model.TransactionOwner;
import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.Classification.Assignment;
import name.abuchen.portfolio.model.ClientReconstruction;
import name.abuchen.portfolio.model.InvestmentVehicle;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.money.Values;

@Repository
class DatabasePortfolioRepository
{
    record PriceObservation(String securityExternalId, java.time.LocalDate priceDate, Instant observedAt,
                    String provider, String kind)
    {
    }

    record LatestPriceUpdate(String securityExternalId, LocalDate date, long value, Long high, Long low, Long volume)
    {
    }

    record HistoricalPriceUpdate(String securityExternalId, LocalDate date, long value)
    {
    }

    record DatabaseDeltaResult(DatabaseImportReport report, boolean changed)
    {
    }

    private final DSLContext database;
    private final WorkspaceRevisionService revisions;
    private final ApplicationEventPublisher events;

    DatabasePortfolioRepository(DSLContext database, WorkspaceRevisionService revisions, ApplicationEventPublisher events)
    {
        this.database = database;
        this.revisions = revisions;
        this.events = events;
    }

    Set<String> managedTaxonomyIds(UUID workspaceId)
    {
        return database.select(TAXONOMIES.PP_EXTERNAL_ID).from(TAXONOMIES)
                        .where(TAXONOMIES.WORKSPACE_ID.eq(workspaceId).and(TAXONOMIES.MANAGED_KEY.isNotNull()))
                        .fetchSet(TAXONOMIES.PP_EXTERNAL_ID);
    }

    @Transactional
    void deleteTaxonomy(UUID workspaceId, String taxonomyId, long expectedDataVersion)
    {
        revisions.validateExpected(workspaceId, expectedDataVersion);
        var taxonomy = database.selectFrom(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(workspaceId)
                        .and(TAXONOMIES.PP_EXTERNAL_ID.eq(taxonomyId))).fetchOne();
        if (taxonomy == null)
            throw new ResourceNotFoundException("Taxonomy not found: " + taxonomyId); //$NON-NLS-1$
        if (taxonomy.getManagedKey() != null)
            throw new IllegalArgumentException("vibefolium-managed classifications are protected from deletion."); //$NON-NLS-1$
        database.deleteFrom(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(workspaceId)
                        .and(TAXONOMIES.ID.eq(taxonomy.getId()))).execute();
        revisions.advance(workspaceId, expectedDataVersion);
    }

    boolean isEmpty(UUID workspaceId)
    {
        return database.fetchCount(ACCOUNTS, ACCOUNTS.WORKSPACE_ID.eq(workspaceId)) == 0
                        && database.fetchCount(INVESTMENT_PORTFOLIOS,
                                        INVESTMENT_PORTFOLIOS.WORKSPACE_ID.eq(workspaceId)) == 0
                        && database.fetchCount(SECURITIES, SECURITIES.WORKSPACE_ID.eq(workspaceId)) == 0;
    }

    @Transactional
    DatabaseImportReport importClient(UUID workspaceId, Client client)
    {
        revisions.lock(workspaceId);
        if (!isEmpty(workspaceId))
            throw new IllegalArgumentException("Database workspace is not empty and cannot be imported again"); //$NON-NLS-1$

        Map<Account, UUID> accountIds = new HashMap<>();
        int rank = 0;
        for (Account account : client.getAccounts())
        {
            UUID id = UUID.randomUUID();
            accountIds.put(account, id);
            database.insertInto(ACCOUNTS).set(ACCOUNTS.ID, id).set(ACCOUNTS.WORKSPACE_ID, workspaceId)
                            .set(ACCOUNTS.PP_EXTERNAL_ID, account.getUUID()).set(ACCOUNTS.NAME, account.getName())
                            .set(ACCOUNTS.CURRENCY_CODE, account.getCurrencyCode()).set(ACCOUNTS.NOTE, account.getNote())
                            .set(ACCOUNTS.RETIRED, account.isRetired()).set(ACCOUNTS.PP_UPDATED_AT, timestamp(account.getUpdatedAt()))
                            .set(ACCOUNTS.RANK, rank++).set(ACCOUNTS.VERSION, 0L)
                            .execute();
        }

        Map<Portfolio, UUID> portfolioIds = new HashMap<>();
        rank = 0;
        for (var portfolio : client.getPortfolios())
        {
            UUID portfolioId = UUID.randomUUID();
            portfolioIds.put(portfolio, portfolioId);
            UUID referenceId = portfolio.getReferenceAccount() == null ? null
                            : accountIds.get(portfolio.getReferenceAccount());
            if (portfolio.getReferenceAccount() != null && referenceId == null)
                throw new IllegalArgumentException("Portfolio references an account outside the imported client"); //$NON-NLS-1$
            database.insertInto(INVESTMENT_PORTFOLIOS).set(INVESTMENT_PORTFOLIOS.ID, portfolioId)
                            .set(INVESTMENT_PORTFOLIOS.WORKSPACE_ID, workspaceId)
                            .set(INVESTMENT_PORTFOLIOS.PP_EXTERNAL_ID, portfolio.getUUID())
                            .set(INVESTMENT_PORTFOLIOS.NAME, portfolio.getName())
                            .set(INVESTMENT_PORTFOLIOS.NOTE, portfolio.getNote())
                            .set(INVESTMENT_PORTFOLIOS.RETIRED, portfolio.isRetired())
                            .set(INVESTMENT_PORTFOLIOS.REFERENCE_ACCOUNT_ID, referenceId)
                            .set(INVESTMENT_PORTFOLIOS.PP_UPDATED_AT, timestamp(portfolio.getUpdatedAt()))
                            .set(INVESTMENT_PORTFOLIOS.RANK, rank++).set(INVESTMENT_PORTFOLIOS.VERSION, 0L).execute();
        }

        int propertyCount = 0;
        int historicalCount = 0;
        int latestCount = 0;
        Map<Security, UUID> securityIds = new HashMap<>();
        rank = 0;
        for (Security security : client.getSecurities())
        {
            UUID id = UUID.randomUUID();
            securityIds.put(security, id);
            database.insertInto(SECURITIES).set(SECURITIES.ID, id).set(SECURITIES.WORKSPACE_ID, workspaceId)
                            .set(SECURITIES.PP_EXTERNAL_ID, security.getUUID()).set(SECURITIES.ONLINE_ID, security.getOnlineId())
                            .set(SECURITIES.NAME, security.getName()).set(SECURITIES.CURRENCY_CODE, security.getCurrencyCode())
                            .set(SECURITIES.TARGET_CURRENCY_CODE, security.getTargetCurrencyCode())
                            .set(SECURITIES.NOTE, security.getNote()).set(SECURITIES.ISIN, security.getIsin())
                            .set(SECURITIES.WKN, security.getWkn()).set(SECURITIES.TICKER_SYMBOL, security.getTickerSymbol())
                            .set(SECURITIES.CALENDAR, security.getCalendar()).set(SECURITIES.RETIRED, security.isRetired())
                            .set(SECURITIES.HISTORICAL_FEED_ID, security.getFeed())
                            .set(SECURITIES.HISTORICAL_FEED_URL, security.getFeedURL())
                            .set(SECURITIES.LATEST_FEED_ID, security.getLatestFeed())
                            .set(SECURITIES.LATEST_FEED_URL, security.getLatestFeedURL())
                            .set(SECURITIES.PP_UPDATED_AT, timestamp(security.getUpdatedAt())).set(SECURITIES.RANK, rank++)
                            .set(SECURITIES.VERSION, 0L).execute();

            int propertyRank = 0;
            for (var property : security.getProperties().toList())
            {
                database.insertInto(SECURITY_PROPERTIES).set(SECURITY_PROPERTIES.ID, UUID.randomUUID())
                                .set(SECURITY_PROPERTIES.SECURITY_ID, id)
                                .set(SECURITY_PROPERTIES.PROPERTY_TYPE, property.getType().name())
                                .set(SECURITY_PROPERTIES.PROPERTY_NAME, property.getName())
                                .set(SECURITY_PROPERTIES.PROPERTY_VALUE, property.getValue())
                                .set(SECURITY_PROPERTIES.RANK, propertyRank++).execute();
                propertyCount++;
            }
            for (var price : security.getPrices())
            {
                insertPrice(id, price.getDate(), "HISTORICAL", price.getValue(), null, null, null, security.getFeed()); //$NON-NLS-1$
                historicalCount++;
            }
            LatestSecurityPrice latest = security.getLatest();
            if (latest != null && latest.getDate() != null)
            {
                insertPrice(id, latest.getDate(), "LATEST", latest.getValue(), available(latest.getHigh()), //$NON-NLS-1$
                                available(latest.getLow()), available(latest.getVolume()), security.getLatestFeed());
                latestCount++;
            }
        }

        TransactionImportReport transactionReport = importTransactions(workspaceId, client, accountIds, portfolioIds,
                        securityIds, Set.of());
        TaxonomyImportReport taxonomyReport = importTaxonomies(workspaceId, client, accountIds, securityIds);

        database.update(WORKSPACES).set(WORKSPACES.BASE_CURRENCY, client.getBaseCurrency())
                        .where(WORKSPACES.ID.eq(workspaceId)).execute();
        revisions.advance(workspaceId);

        List<MigrationArea> areas = List.of(new MigrationArea("taxonomies", "SUPPORTED", client.getTaxonomies().size()), //$NON-NLS-1$ //$NON-NLS-2$
                        new MigrationArea("watchlists", "NOT_YET_MIGRATED", client.getWatchlists().size()), //$NON-NLS-1$ //$NON-NLS-2$
                        new MigrationArea("investment-plans", "NOT_YET_MIGRATED", client.getPlans().size())); //$NON-NLS-1$ //$NON-NLS-2$
        return new DatabaseImportReport(client.getAccounts().size(), client.getPortfolios().size(),
                        client.getSecurities().size(), propertyCount, historicalCount, latestCount, transactionReport,
                        taxonomyReport, areas);
    }

    @Transactional
    DatabaseImportReport replaceClient(UUID workspaceId, long expectedDataVersion, Client client)
    {
        revisions.validateExpected(workspaceId, expectedDataVersion);

        database.deleteFrom(CLASSIFICATION_ASSIGNMENTS)
                        .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId)).execute();
        database.deleteFrom(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(workspaceId)).execute();
        database.deleteFrom(ECONOMIC_EVENTS).where(ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId)).execute();
        database.deleteFrom(INVESTMENT_PORTFOLIOS)
                        .where(INVESTMENT_PORTFOLIOS.WORKSPACE_ID.eq(workspaceId)).execute();
        database.deleteFrom(ACCOUNTS).where(ACCOUNTS.WORKSPACE_ID.eq(workspaceId)).execute();
        database.deleteFrom(SECURITIES).where(SECURITIES.WORKSPACE_ID.eq(workspaceId)).execute();

        return importClient(workspaceId, client);
    }

    @Transactional
    DatabaseDeltaResult appendClientDelta(UUID workspaceId, long expectedDataVersion, Client client,
                    String expectedClassificationToken)
    {
        revisions.validateExpected(workspaceId, expectedDataVersion);
        if (!Objects.equals(expectedClassificationToken, classificationToken(workspaceId, true)))
            throw new WorkspaceRevisionConflictException(
                            "The classifications changed during the CSV import session; create a new import session"); //$NON-NLS-1$

        Map<String, UUID> storedAccounts = database.select(ACCOUNTS.PP_EXTERNAL_ID, ACCOUNTS.ID).from(ACCOUNTS)
                        .where(ACCOUNTS.WORKSPACE_ID.eq(workspaceId)).fetchMap(ACCOUNTS.PP_EXTERNAL_ID, ACCOUNTS.ID);
        Map<Account, UUID> accountIds = new IdentityHashMap<>();
        int accountRank = nextRank(ACCOUNTS.RANK, ACCOUNTS.WORKSPACE_ID.eq(workspaceId));
        int newAccounts = 0;
        Set<String> clientAccountIds = new java.util.HashSet<>();
        for (Account account : client.getAccounts())
        {
            requireUniqueExternalId(clientAccountIds, account.getUUID(), "account"); //$NON-NLS-1$
            UUID id = storedAccounts.get(account.getUUID());
            if (id == null)
            {
                id = UUID.randomUUID();
                database.insertInto(ACCOUNTS).set(ACCOUNTS.ID, id).set(ACCOUNTS.WORKSPACE_ID, workspaceId)
                                .set(ACCOUNTS.PP_EXTERNAL_ID, account.getUUID()).set(ACCOUNTS.NAME, account.getName())
                                .set(ACCOUNTS.CURRENCY_CODE, account.getCurrencyCode()).set(ACCOUNTS.NOTE, account.getNote())
                                .set(ACCOUNTS.RETIRED, account.isRetired())
                                .set(ACCOUNTS.PP_UPDATED_AT, timestamp(account.getUpdatedAt()))
                                .set(ACCOUNTS.RANK, accountRank++).set(ACCOUNTS.VERSION, 0L).execute();
                storedAccounts.put(account.getUUID(), id);
                newAccounts++;
            }
            accountIds.put(account, id);
        }

        Map<String, UUID> storedPortfolios = database
                        .select(INVESTMENT_PORTFOLIOS.PP_EXTERNAL_ID, INVESTMENT_PORTFOLIOS.ID)
                        .from(INVESTMENT_PORTFOLIOS).where(INVESTMENT_PORTFOLIOS.WORKSPACE_ID.eq(workspaceId))
                        .fetchMap(INVESTMENT_PORTFOLIOS.PP_EXTERNAL_ID, INVESTMENT_PORTFOLIOS.ID);
        Map<Portfolio, UUID> portfolioIds = new IdentityHashMap<>();
        int portfolioRank = nextRank(INVESTMENT_PORTFOLIOS.RANK,
                        INVESTMENT_PORTFOLIOS.WORKSPACE_ID.eq(workspaceId));
        int newPortfolios = 0;
        Set<String> clientPortfolioIds = new java.util.HashSet<>();
        for (Portfolio portfolio : client.getPortfolios())
        {
            requireUniqueExternalId(clientPortfolioIds, portfolio.getUUID(), "portfolio"); //$NON-NLS-1$
            UUID id = storedPortfolios.get(portfolio.getUUID());
            if (id == null)
            {
                UUID referenceId = portfolio.getReferenceAccount() == null ? null
                                : accountIds.get(portfolio.getReferenceAccount());
                if (portfolio.getReferenceAccount() != null && referenceId == null)
                    throw new IllegalArgumentException("Portfolio references an account outside the CSV client"); //$NON-NLS-1$
                id = UUID.randomUUID();
                database.insertInto(INVESTMENT_PORTFOLIOS).set(INVESTMENT_PORTFOLIOS.ID, id)
                                .set(INVESTMENT_PORTFOLIOS.WORKSPACE_ID, workspaceId)
                                .set(INVESTMENT_PORTFOLIOS.PP_EXTERNAL_ID, portfolio.getUUID())
                                .set(INVESTMENT_PORTFOLIOS.NAME, portfolio.getName())
                                .set(INVESTMENT_PORTFOLIOS.NOTE, portfolio.getNote())
                                .set(INVESTMENT_PORTFOLIOS.RETIRED, portfolio.isRetired())
                                .set(INVESTMENT_PORTFOLIOS.REFERENCE_ACCOUNT_ID, referenceId)
                                .set(INVESTMENT_PORTFOLIOS.PP_UPDATED_AT, timestamp(portfolio.getUpdatedAt()))
                                .set(INVESTMENT_PORTFOLIOS.RANK, portfolioRank++)
                                .set(INVESTMENT_PORTFOLIOS.VERSION, 0L).execute();
                storedPortfolios.put(portfolio.getUUID(), id);
                newPortfolios++;
            }
            portfolioIds.put(portfolio, id);
        }

        Map<String, UUID> storedSecurities = database.select(SECURITIES.PP_EXTERNAL_ID, SECURITIES.ID)
                        .from(SECURITIES).where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                        .fetchMap(SECURITIES.PP_EXTERNAL_ID, SECURITIES.ID);
        Map<Security, UUID> securityIds = new IdentityHashMap<>();
        int securityRank = nextRank(SECURITIES.RANK, SECURITIES.WORKSPACE_ID.eq(workspaceId));
        int newSecurities = 0, propertyCount = 0, historicalCount = 0, latestCount = 0;
        Set<String> clientSecurityIds = new java.util.HashSet<>();
        for (Security security : client.getSecurities())
        {
            requireUniqueExternalId(clientSecurityIds, security.getUUID(), "security"); //$NON-NLS-1$
            UUID id = storedSecurities.get(security.getUUID());
            if (id == null)
            {
                id = UUID.randomUUID();
                database.insertInto(SECURITIES).set(SECURITIES.ID, id).set(SECURITIES.WORKSPACE_ID, workspaceId)
                                .set(SECURITIES.PP_EXTERNAL_ID, security.getUUID())
                                .set(SECURITIES.ONLINE_ID, security.getOnlineId()).set(SECURITIES.NAME, security.getName())
                                .set(SECURITIES.CURRENCY_CODE, security.getCurrencyCode())
                                .set(SECURITIES.TARGET_CURRENCY_CODE, security.getTargetCurrencyCode())
                                .set(SECURITIES.NOTE, security.getNote()).set(SECURITIES.ISIN, security.getIsin())
                                .set(SECURITIES.WKN, security.getWkn())
                                .set(SECURITIES.TICKER_SYMBOL, security.getTickerSymbol())
                                .set(SECURITIES.CALENDAR, security.getCalendar()).set(SECURITIES.RETIRED, security.isRetired())
                                .set(SECURITIES.HISTORICAL_FEED_ID, security.getFeed())
                                .set(SECURITIES.HISTORICAL_FEED_URL, security.getFeedURL())
                                .set(SECURITIES.LATEST_FEED_ID, security.getLatestFeed())
                                .set(SECURITIES.LATEST_FEED_URL, security.getLatestFeedURL())
                                .set(SECURITIES.PP_UPDATED_AT, timestamp(security.getUpdatedAt()))
                                .set(SECURITIES.RANK, securityRank++).set(SECURITIES.VERSION, 0L).execute();
                int propertyRank = 0;
                for (var property : security.getProperties().toList())
                {
                    database.insertInto(SECURITY_PROPERTIES).set(SECURITY_PROPERTIES.ID, UUID.randomUUID())
                                    .set(SECURITY_PROPERTIES.SECURITY_ID, id)
                                    .set(SECURITY_PROPERTIES.PROPERTY_TYPE, property.getType().name())
                                    .set(SECURITY_PROPERTIES.PROPERTY_NAME, property.getName())
                                    .set(SECURITY_PROPERTIES.PROPERTY_VALUE, property.getValue())
                                    .set(SECURITY_PROPERTIES.RANK, propertyRank++).execute();
                    propertyCount++;
                }
                for (SecurityPrice price : security.getPrices())
                {
                    insertPrice(id, price.getDate(), "HISTORICAL", price.getValue(), null, null, null, //$NON-NLS-1$
                                    security.getFeed());
                    historicalCount++;
                }
                LatestSecurityPrice latest = security.getLatest();
                if (latest != null && latest.getDate() != null)
                {
                    insertPrice(id, latest.getDate(), "LATEST", latest.getValue(), available(latest.getHigh()), //$NON-NLS-1$
                                    available(latest.getLow()), available(latest.getVolume()), security.getLatestFeed());
                    latestCount++;
                }
                storedSecurities.put(security.getUUID(), id);
                newSecurities++;
            }
            securityIds.put(security, id);
        }

        Set<String> existingTransactions = database.select(TRANSACTION_LEGS.PP_EXTERNAL_ID).from(TRANSACTION_LEGS)
                        .where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId)).fetchSet(TRANSACTION_LEGS.PP_EXTERNAL_ID);
        TransactionImportReport transactions = importTransactions(workspaceId, client, accountIds, portfolioIds,
                        securityIds, existingTransactions);
        boolean changed = newAccounts + newPortfolios + newSecurities + transactions.economicEvents()
                        + transactions.transactionLegs() > 0;
        if (changed)
            revisions.advance(workspaceId, expectedDataVersion);

        var taxonomyReport = new TaxonomyImportReport(0, 0, 0, 0);
        var areas = List.of(new MigrationArea("taxonomies", "UNCHANGED", 0)); //$NON-NLS-1$ //$NON-NLS-2$
        var report = new DatabaseImportReport(newAccounts, newPortfolios, newSecurities, propertyCount,
                        historicalCount, latestCount, transactions, taxonomyReport, areas);
        return new DatabaseDeltaResult(report, changed);
    }

    @Transactional
    boolean upsertLatestPrices(UUID workspaceId, long expectedDataVersion, Collection<LatestPriceUpdate> updates,
                    Collection<String> observedSecurityIds, Instant observedAt, String provider)
    {
        revisions.validateExpected(workspaceId, expectedDataVersion);
        int latest = upsertLatestPriceRows(workspaceId, updates, observedSecurityIds, observedAt, provider);
        return finishQuoteUpdate(workspaceId, expectedDataVersion, latest, 0);
    }

    @Transactional
    boolean upsertHistoricalPrices(UUID workspaceId, long expectedDataVersion,
                    Collection<HistoricalPriceUpdate> updates, String provider)
    {
        revisions.validateExpected(workspaceId, expectedDataVersion);
        int historical = upsertHistoricalPriceRows(workspaceId, updates, provider);
        return finishQuoteUpdate(workspaceId, expectedDataVersion, 0, historical);
    }

    @Transactional
    boolean upsertMarketData(UUID workspaceId, long expectedDataVersion, Collection<LatestPriceUpdate> latestUpdates,
                    Collection<String> observedSecurityIds, Instant observedAt,
                    Collection<HistoricalPriceUpdate> historicalUpdates, String provider)
    {
        revisions.validateExpected(workspaceId, expectedDataVersion);
        int latest = upsertLatestPriceRows(workspaceId, latestUpdates, observedSecurityIds, observedAt,
                        provider);
        int historical = upsertHistoricalPriceRows(workspaceId, historicalUpdates, provider);
        return finishQuoteUpdate(workspaceId, expectedDataVersion, latest, historical);
    }

    private boolean finishQuoteUpdate(UUID workspaceId, long expectedDataVersion, int latest, int historical)
    {
        if (latest == 0 && historical == 0)
            return false;
        revisions.advance(workspaceId, expectedDataVersion);
        events.publishEvent(new QuoteMonitoring.Stored(latest, historical));
        return true;
    }

    private int upsertLatestPriceRows(UUID workspaceId, Collection<LatestPriceUpdate> updates,
                    Collection<String> observedSecurityIds, Instant observedAt, String provider)
    {
        Map<String, UUID> securityIds = securityIds(workspaceId,
                        java.util.stream.Stream.concat(updates.stream().map(LatestPriceUpdate::securityExternalId),
                                        observedSecurityIds.stream()).collect(java.util.stream.Collectors.toSet()));
        int changed = 0;
        java.util.Set<String> updated = new java.util.HashSet<>();

        for (LatestPriceUpdate update : updates)
        {
            UUID securityId = requiredSecurityId(securityIds, update.securityExternalId());
            var existing = database.selectFrom(SECURITY_PRICES)
                            .where(SECURITY_PRICES.SECURITY_ID.eq(securityId))
                            .and(SECURITY_PRICES.PRICE_KIND.eq("LATEST")) //$NON-NLS-1$
                            .orderBy(SECURITY_PRICES.PRICE_DATE.desc()).limit(1).forUpdate().fetchOne();
            if (existing == null)
            {
                changed += database.insertInto(SECURITY_PRICES).set(SECURITY_PRICES.ID, UUID.randomUUID())
                                .set(SECURITY_PRICES.SECURITY_ID, securityId)
                                .set(SECURITY_PRICES.PRICE_DATE, update.date())
                                .set(SECURITY_PRICES.PRICE_KIND, "LATEST") //$NON-NLS-1$
                                .set(SECURITY_PRICES.PRICE_SCALED, update.value())
                                .set(SECURITY_PRICES.HIGH_SCALED, update.high())
                                .set(SECURITY_PRICES.LOW_SCALED, update.low())
                                .set(SECURITY_PRICES.VOLUME, update.volume())
                                .set(SECURITY_PRICES.PROVIDER_ID, provider)
                                .set(SECURITY_PRICES.OBSERVED_AT, timestamp(observedAt))
                                .set(SECURITY_PRICES.VERSION, 0L).execute();
            }
            else if (!Objects.equals(existing.getPriceDate(), update.date())
                            || existing.getPriceScaled() != update.value()
                            || !Objects.equals(existing.getHighScaled(), update.high())
                            || !Objects.equals(existing.getLowScaled(), update.low())
                            || !Objects.equals(existing.getVolume(), update.volume()))
            {
                changed += database.update(SECURITY_PRICES).set(SECURITY_PRICES.PRICE_DATE, update.date())
                                .set(SECURITY_PRICES.PRICE_SCALED, update.value())
                                .set(SECURITY_PRICES.HIGH_SCALED, update.high())
                                .set(SECURITY_PRICES.LOW_SCALED, update.low())
                                .set(SECURITY_PRICES.VOLUME, update.volume())
                                .set(SECURITY_PRICES.PROVIDER_ID, provider)
                                .set(SECURITY_PRICES.OBSERVED_AT, timestamp(observedAt))
                                .set(SECURITY_PRICES.VERSION, existing.getVersion() + 1)
                                .where(SECURITY_PRICES.ID.eq(existing.getId())).execute();
            }
            else
            {
                touchLatestPrice(existing.getId(), observedAt, provider);
            }
            updated.add(update.securityExternalId());
        }

        for (String externalId : observedSecurityIds)
        {
            if (updated.contains(externalId))
                continue;
            UUID securityId = requiredSecurityId(securityIds, externalId);
            UUID latestId = database.select(SECURITY_PRICES.ID).from(SECURITY_PRICES)
                            .where(SECURITY_PRICES.SECURITY_ID.eq(securityId))
                            .and(SECURITY_PRICES.PRICE_KIND.eq("LATEST")) //$NON-NLS-1$
                            .orderBy(SECURITY_PRICES.PRICE_DATE.desc()).limit(1).fetchOne(SECURITY_PRICES.ID);
            if (latestId != null)
                touchLatestPrice(latestId, observedAt, provider);
        }

        return changed;
    }

    private int upsertHistoricalPriceRows(UUID workspaceId, Collection<HistoricalPriceUpdate> updates,
                    String provider)
    {
        Map<String, UUID> securityIds = securityIds(workspaceId,
                        updates.stream().map(HistoricalPriceUpdate::securityExternalId)
                                        .collect(java.util.stream.Collectors.toSet()));
        int changed = 0;
        for (HistoricalPriceUpdate update : updates)
        {
            UUID securityId = requiredSecurityId(securityIds, update.securityExternalId());
            var existing = database.selectFrom(SECURITY_PRICES)
                            .where(SECURITY_PRICES.SECURITY_ID.eq(securityId))
                            .and(SECURITY_PRICES.PRICE_DATE.eq(update.date()))
                            .and(SECURITY_PRICES.PRICE_KIND.eq("HISTORICAL")) //$NON-NLS-1$
                            .forUpdate().fetchOne();
            if (existing == null)
            {
                changed += database.insertInto(SECURITY_PRICES).set(SECURITY_PRICES.ID, UUID.randomUUID())
                                .set(SECURITY_PRICES.SECURITY_ID, securityId)
                                .set(SECURITY_PRICES.PRICE_DATE, update.date())
                                .set(SECURITY_PRICES.PRICE_KIND, "HISTORICAL") //$NON-NLS-1$
                                .set(SECURITY_PRICES.PRICE_SCALED, update.value())
                                .set(SECURITY_PRICES.PROVIDER_ID, provider)
                                .set(SECURITY_PRICES.VERSION, 0L).execute();
            }
            else if (existing.getPriceScaled() != update.value())
            {
                changed += database.update(SECURITY_PRICES).set(SECURITY_PRICES.PRICE_SCALED, update.value())
                                .set(SECURITY_PRICES.PROVIDER_ID, provider)
                                .set(SECURITY_PRICES.VERSION, existing.getVersion() + 1)
                                .where(SECURITY_PRICES.ID.eq(existing.getId())).execute();
            }
        }
        return changed;
    }

    String classificationToken(UUID workspaceId)
    {
        return classificationToken(workspaceId, false);
    }

    private String classificationToken(UUID workspaceId, boolean lock)
    {
        try
        {
            MessageDigest digest = MessageDigest.getInstance("SHA-256"); //$NON-NLS-1$
            var taxonomies = database.selectFrom(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(workspaceId))
                            .orderBy(TAXONOMIES.ID);
            var classifications = database.selectFrom(CLASSIFICATIONS)
                            .where(CLASSIFICATIONS.WORKSPACE_ID.eq(workspaceId)).orderBy(CLASSIFICATIONS.ID);
            var assignments = database.selectFrom(CLASSIFICATION_ASSIGNMENTS)
                            .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId))
                            .orderBy(CLASSIFICATION_ASSIGNMENTS.ID);
            var states = database.selectFrom(SECURITY_CLASSIFICATION_STATES)
                            .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId))
                            .orderBy(SECURITY_CLASSIFICATION_STATES.SECURITY_ID,
                                            SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID);
            updateDigest(digest, lock ? taxonomies.forUpdate().fetch() : taxonomies.fetch());
            updateDigest(digest, lock ? classifications.forUpdate().fetch() : classifications.fetch());
            updateDigest(digest, lock ? assignments.forUpdate().fetch() : assignments.fetch());
            updateDigest(digest, lock ? states.forUpdate().fetch() : states.fetch());
            return HexFormat.of().formatHex(digest.digest());
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new IllegalStateException("SHA-256 is not available", e); //$NON-NLS-1$
        }
    }

    private static void updateDigest(MessageDigest digest, Result<? extends Record> rows)
    {
        for (Record row : rows)
        {
            for (int index = 0; index < row.size(); index++)
            {
                Object value = row.get(index);
                digest.update((value == null ? "<null>" : value.toString()).getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
                digest.update((byte) 0);
            }
            digest.update((byte) 1);
        }
    }

    private int nextRank(TableField<?, Integer> rank, Condition condition)
    {
        Integer value = database.select(org.jooq.impl.DSL.coalesce(org.jooq.impl.DSL.max(rank), -1).plus(1))
                        .from(rank.getTable()).where(condition).fetchSingle().value1();
        return value == null ? 0 : value;
    }

    private static void requireUniqueExternalId(Set<String> seen, String externalId, String entity)
    {
        if (externalId == null || externalId.isBlank())
            throw new IllegalArgumentException("CSV client contains a " + entity + " without a PP external ID"); //$NON-NLS-1$ //$NON-NLS-2$
        if (!seen.add(externalId))
            throw new IllegalArgumentException("CSV client contains duplicate " + entity //$NON-NLS-1$
                            + " PP external ID: " + externalId); //$NON-NLS-1$
    }

    private Map<String, UUID> securityIds(UUID workspaceId, Collection<String> externalIds)
    {
        if (externalIds.isEmpty())
            return Map.of();
        return database.select(SECURITIES.PP_EXTERNAL_ID, SECURITIES.ID).from(SECURITIES)
                        .where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITIES.PP_EXTERNAL_ID.in(externalIds))
                        .fetchMap(SECURITIES.PP_EXTERNAL_ID, SECURITIES.ID);
    }

    private static UUID requiredSecurityId(Map<String, UUID> securityIds, String externalId)
    {
        UUID id = securityIds.get(externalId);
        if (id == null)
            throw new ResourceNotFoundException("Security not found for PP external ID: " + externalId); //$NON-NLS-1$
        return id;
    }

    private void touchLatestPrice(UUID priceId, Instant observedAt, String provider)
    {
        database.update(SECURITY_PRICES).set(SECURITY_PRICES.OBSERVED_AT, timestamp(observedAt))
                        .set(SECURITY_PRICES.PROVIDER_ID, provider).where(SECURITY_PRICES.ID.eq(priceId)).execute();
    }

    private TaxonomyImportReport importTaxonomies(UUID workspaceId, Client client, Map<Account, UUID> accountIds,
                    Map<Security, UUID> securityIds)
    {
        int classifications = 0;
        int assignments = 0;
        int auxiliaryPayloads = 0;
        int taxonomyRank = 0;
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        for (Taxonomy taxonomy : client.getTaxonomies())
        {
            if (taxonomy.getRoot() == null)
                throw new IllegalArgumentException("Taxonomy has no root: " + taxonomy.getId()); //$NON-NLS-1$
            if (Classification.UNASSIGNED_ID.equals(taxonomy.getRoot().getId()))
                throw new IllegalArgumentException("Synthetic unassigned node cannot be a persisted taxonomy root"); //$NON-NLS-1$

            UUID taxonomyId = UUID.randomUUID();
            String managedKey = java.util.Arrays.stream(AutomaticTaxonomy.values())
                            .filter(value -> AutomaticTaxonomy.SOURCE.equals(taxonomy.getSource()))
                            .filter(value -> value.externalId().equals(taxonomy.getId())).map(value -> value.key)
                            .findFirst().orElse(null);
            database.insertInto(TAXONOMIES).set(TAXONOMIES.ID, taxonomyId)
                            .set(TAXONOMIES.WORKSPACE_ID, workspaceId)
                            .set(TAXONOMIES.PP_EXTERNAL_ID, taxonomy.getId()).set(TAXONOMIES.NAME, taxonomy.getName())
                            .set(TAXONOMIES.SOURCE, taxonomy.getSource())
                            .set(TAXONOMIES.DIMENSIONS, TaxonomyDataJson.writeStrings(taxonomy.getDimensions()))
                            .set(TAXONOMIES.MANAGED_KEY, managedKey)
                            .set(TAXONOMIES.RANK, taxonomyRank++).set(TAXONOMIES.VERSION, 0L)
                            .set(TAXONOMIES.CREATED_AT, now).set(TAXONOMIES.UPDATED_AT, now).execute();
            if (taxonomy.getDimensions() != null && !taxonomy.getDimensions().isEmpty())
                auxiliaryPayloads++;

            Map<Classification, UUID> classificationIds = new IdentityHashMap<>();
            Map<Classification, Boolean> visiting = new IdentityHashMap<>();
            int[] counts = importClassification(workspaceId, taxonomyId, taxonomy.getRoot(), null, 0,
                            classificationIds, visiting, accountIds, securityIds);
            classifications += counts[0];
            assignments += counts[1];
            auxiliaryPayloads += counts[2];
        }
        return new TaxonomyImportReport(client.getTaxonomies().size(), classifications, assignments,
                        auxiliaryPayloads);
    }

    private int[] importClassification(UUID workspaceId, UUID taxonomyId, Classification classification,
                    UUID parentId, int siblingRank, Map<Classification, UUID> classificationIds,
                    Map<Classification, Boolean> visiting, Map<Account, UUID> accountIds, Map<Security, UUID> securityIds)
    {
        if (Classification.UNASSIGNED_ID.equals(classification.getId()))
            throw new IllegalArgumentException("Synthetic unassigned classification must not be persisted"); //$NON-NLS-1$
        if (visiting.put(classification, Boolean.TRUE) != null)
            throw new IllegalArgumentException("Cycle or repeated node in taxonomy classification tree"); //$NON-NLS-1$

        UUID classificationId = UUID.randomUUID();
        if (classificationIds.put(classification, classificationId) != null)
            throw new IllegalArgumentException("Classification occurs more than once in taxonomy tree"); //$NON-NLS-1$
        Map<String, Object> data = ClientReconstruction.classificationData(classification);
        database.insertInto(CLASSIFICATIONS).set(CLASSIFICATIONS.ID, classificationId)
                        .set(CLASSIFICATIONS.WORKSPACE_ID, workspaceId).set(CLASSIFICATIONS.TAXONOMY_ID, taxonomyId)
                        .set(CLASSIFICATIONS.PP_EXTERNAL_ID, classification.getId())
                        .set(CLASSIFICATIONS.PARENT_CLASSIFICATION_ID, parentId).set(CLASSIFICATIONS.NAME, classification.getName())
                        .set(CLASSIFICATIONS.DESCRIPTION, classification.getNote()).set(CLASSIFICATIONS.COLOR, classification.getColor())
                        .set(CLASSIFICATIONS.WEIGHT_SCALED, classification.getWeight()).set(CLASSIFICATIONS.RANK, siblingRank)
                        .set(CLASSIFICATIONS.PP_RANK, classification.getRank())
                        .set(CLASSIFICATIONS.AUXILIARY_DATA, TaxonomyDataJson.write(data)).execute();

        int assignmentCount = 0;
        int payloadCount = data.isEmpty() ? 0 : 1;
        int assignmentRank = 0;
        for (Assignment assignment : classification.getAssignments())
        {
            InvestmentVehicle vehicle = assignment.getInvestmentVehicle();
            UUID accountId = vehicle instanceof Account account ? accountIds.get(account) : null;
            UUID securityId = vehicle instanceof Security security ? securityIds.get(security) : null;
            if (accountId == null && securityId == null)
                throw new IllegalArgumentException("Taxonomy assignment target is outside the imported client or unsupported: " //$NON-NLS-1$
                                + (vehicle == null ? "null" : vehicle.getClass().getName())); //$NON-NLS-1$
            Map<String, Object> assignmentData = ClientReconstruction.assignmentData(assignment);
            // A PP file is a user-owned interchange format. Web-only provenance is deliberately
            // discarded at this boundary so imported assignments cannot silently claim AUTO ownership.
            assignmentData.remove(ClassificationMetadata.SOURCE_TYPE);
            assignmentData.remove(ClassificationMetadata.PROVIDER);
            assignmentData.remove(ClassificationMetadata.PROVIDER_KEY);
            assignmentData.remove(ClassificationMetadata.PROVIDER_VERSION);
            assignmentData.remove(ClassificationMetadata.PROVIDER_QUALITY);
            assignmentData.remove(ClassificationMetadata.EXPOSURE_BASIS);
            assignmentData.remove(ClassificationMetadata.NORMALIZATION_VERSION);
            assignmentData.remove(ClassificationMetadata.AS_OF_DATE);
            assignmentData.remove(ClassificationMetadata.LAST_REFRESHED_AT);
            database.insertInto(CLASSIFICATION_ASSIGNMENTS).set(CLASSIFICATION_ASSIGNMENTS.ID, UUID.randomUUID())
                            .set(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID, workspaceId)
                            .set(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID, classificationId)
                            .set(CLASSIFICATION_ASSIGNMENTS.TARGET_KIND, accountId != null ? "ACCOUNT" : "SECURITY") //$NON-NLS-1$ //$NON-NLS-2$
                            .set(CLASSIFICATION_ASSIGNMENTS.ACCOUNT_ID, accountId)
                            .set(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID, securityId)
                            .set(CLASSIFICATION_ASSIGNMENTS.WEIGHT_SCALED, assignment.getWeight())
                            .set(CLASSIFICATION_ASSIGNMENTS.RANK, assignmentRank++)
                            .set(CLASSIFICATION_ASSIGNMENTS.PP_RANK, assignment.getRank())
                            .set(CLASSIFICATION_ASSIGNMENTS.SOURCE_TYPE, "MANUAL") //$NON-NLS-1$
                            .set(CLASSIFICATION_ASSIGNMENTS.AUXILIARY_DATA, TaxonomyDataJson.write(assignmentData)).execute();
            assignmentCount++;
            if (!assignmentData.isEmpty())
                payloadCount++;
        }

        int classificationCount = 1;
        for (int rank = 0; rank < classification.getChildren().size(); rank++)
        {
            Classification child = classification.getChildren().get(rank);
            if (child.getParent() != classification)
                throw new IllegalArgumentException("Classification parent pointer does not match tree membership"); //$NON-NLS-1$
            int[] childCounts = importClassification(workspaceId, taxonomyId, child, classificationId, rank,
                            classificationIds, visiting, accountIds, securityIds);
            classificationCount += childCounts[0];
            assignmentCount += childCounts[1];
            payloadCount += childCounts[2];
        }
        visiting.remove(classification);
        return new int[] { classificationCount, assignmentCount, payloadCount };
    }

    private TransactionImportReport importTransactions(UUID workspaceId, Client client, Map<Account, UUID> accountIds,
                    Map<Portfolio, UUID> portfolioIds, Map<Security, UUID> securityIds,
                    Set<String> existingTransactionIds)
    {
        record Owned(TransactionOwner<?> owner, Transaction transaction) {}
        List<Owned> source = new ArrayList<>();
        client.getAccounts().forEach(owner -> owner.getTransactions().forEach(tx -> source.add(new Owned(owner, tx))));
        client.getPortfolios().forEach(owner -> owner.getTransactions().forEach(tx -> source.add(new Owned(owner, tx))));
        Set<String> sourceIds = new java.util.HashSet<>();
        for (Owned owned : source)
            requireUniqueExternalId(sourceIds, owned.transaction().getUUID(), "transaction"); //$NON-NLS-1$
        Map<Transaction, Boolean> seen = new IdentityHashMap<>();
        EconomicEventValidator validator = new EconomicEventValidator();
        int events = 0, legs = 0, units = 0, buySell = 0, accountTransfers = 0, portfolioTransfers = 0, standalone = 0;
        int eventRank = nextRank(ECONOMIC_EVENTS.RANK, ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId));

        for (Owned owned : source)
        {
            Transaction transaction = owned.transaction();
            if (seen.containsKey(transaction))
                continue;

            List<Owned> eventLegs;
            String eventType;
            if (transaction.getCrossEntry() instanceof BuySellEntry entry)
            {
                eventType = entry.getPortfolioTransaction().getType().name();
                eventLegs = List.of(new Owned(entry.getAccount(), entry.getAccountTransaction()),
                                new Owned(entry.getPortfolio(), entry.getPortfolioTransaction()));
            }
            else if (transaction.getCrossEntry() instanceof AccountTransferEntry entry)
            {
                eventType = "ACCOUNT_TRANSFER"; //$NON-NLS-1$
                eventLegs = List.of(new Owned(entry.getSourceAccount(), entry.getSourceTransaction()),
                                new Owned(entry.getTargetAccount(), entry.getTargetTransaction()));
            }
            else if (transaction.getCrossEntry() instanceof PortfolioTransferEntry entry)
            {
                eventType = "PORTFOLIO_TRANSFER"; //$NON-NLS-1$
                eventLegs = List.of(new Owned(entry.getSourcePortfolio(), entry.getSourceTransaction()),
                                new Owned(entry.getTargetPortfolio(), entry.getTargetTransaction()));
            }
            else if (transaction.getCrossEntry() != null)
            {
                throw new IllegalArgumentException("Unsupported PP CrossEntry: " //$NON-NLS-1$
                                + transaction.getCrossEntry().getClass().getName());
            }
            else
            {
                eventType = normalizedType(transaction);
                eventLegs = List.of(owned);
            }

            long existingLegs = eventLegs.stream().filter(leg -> existingTransactionIds
                            .contains(leg.transaction().getUUID())).count();
            if (existingLegs != 0 && existingLegs != eventLegs.size())
            {
                if (!(transaction.getCrossEntry() instanceof AccountTransferEntry) || existingLegs != 1)
                    throw new IllegalArgumentException(
                                    "Only part of a PP cross-entry event already exists in the database"); //$NON-NLS-1$

                var shape = eventLegs.stream().map(leg -> new EconomicEventValidator.Leg("ACCOUNT", //$NON-NLS-1$
                                ppType(leg.transaction()), null, leg.transaction().getShares())).toList();
                validator.validate(eventType, shape);
                int existingRank = existingTransactionIds.contains(eventLegs.getFirst().transaction().getUUID()) ? 0 : 1;
                Owned stored = eventLegs.get(existingRank);
                Owned added = eventLegs.get(1 - existingRank);
                var storedLeg = database.selectFrom(TRANSACTION_LEGS)
                                .where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId))
                                .and(TRANSACTION_LEGS.PP_EXTERNAL_ID.eq(stored.transaction().getUUID())).fetchOne();
                if (storedLeg == null || !"STANDALONE".equals(storedLeg.getLegRole()) //$NON-NLS-1$
                                || database.fetchCount(TRANSACTION_LEGS,
                                                TRANSACTION_LEGS.EVENT_ID.eq(storedLeg.getEventId())) != 1)
                    throw new IllegalArgumentException("Persisted transfer counterpart is not an unmatched standalone transaction"); //$NON-NLS-1$

                database.update(ECONOMIC_EVENTS).set(ECONOMIC_EVENTS.EVENT_TYPE, "ACCOUNT_TRANSFER") //$NON-NLS-1$
                                .set(ECONOMIC_EVENTS.EVENT_TIME, eventLegs.getFirst().transaction().getDateTime())
                                .set(ECONOMIC_EVENTS.VERSION, ECONOMIC_EVENTS.VERSION.plus(1L))
                                .where(ECONOMIC_EVENTS.ID.eq(storedLeg.getEventId())).execute();
                database.update(TRANSACTION_LEGS)
                                .set(TRANSACTION_LEGS.LEG_ROLE, existingRank == 0 ? "SOURCE" : "DESTINATION") //$NON-NLS-1$ //$NON-NLS-2$
                                .set(TRANSACTION_LEGS.PP_TRANSACTION_TYPE,
                                                existingRank == 0 ? "TRANSFER_OUT" : "TRANSFER_IN") //$NON-NLS-1$ //$NON-NLS-2$
                                .set(TRANSACTION_LEGS.RANK, existingRank)
                                .set(TRANSACTION_LEGS.VERSION, TRANSACTION_LEGS.VERSION.plus(1L))
                                .where(TRANSACTION_LEGS.ID.eq(storedLeg.getId())).execute();

                Transaction tx = added.transaction();
                UUID ownerId = accountIds.get(added.owner());
                if (ownerId == null)
                    throw new IllegalArgumentException("Transaction owner is outside the imported client: " + tx.getUUID()); //$NON-NLS-1$
                UUID legId = UUID.randomUUID();
                database.insertInto(TRANSACTION_LEGS).set(TRANSACTION_LEGS.ID, legId)
                                .set(TRANSACTION_LEGS.WORKSPACE_ID, workspaceId)
                                .set(TRANSACTION_LEGS.EVENT_ID, storedLeg.getEventId())
                                .set(TRANSACTION_LEGS.PP_EXTERNAL_ID, tx.getUUID())
                                .set(TRANSACTION_LEGS.LEG_KIND, "ACCOUNT") //$NON-NLS-1$
                                .set(TRANSACTION_LEGS.LEG_ROLE, existingRank == 0 ? "DESTINATION" : "SOURCE") //$NON-NLS-1$ //$NON-NLS-2$
                                .set(TRANSACTION_LEGS.PP_TRANSACTION_TYPE, ppType(tx))
                                .set(TRANSACTION_LEGS.ACCOUNT_ID, ownerId)
                                .set(TRANSACTION_LEGS.INVESTMENT_PORTFOLIO_ID, (UUID) null)
                                .set(TRANSACTION_LEGS.TRANSACTION_TIME, tx.getDateTime())
                                .set(TRANSACTION_LEGS.EX_DATE_TIME, ((AccountTransaction) tx).getExDate())
                                .set(TRANSACTION_LEGS.CURRENCY_CODE, tx.getCurrencyCode())
                                .set(TRANSACTION_LEGS.AMOUNT_MINOR, tx.getAmount())
                                .set(TRANSACTION_LEGS.SECURITY_ID, (UUID) null)
                                .set(TRANSACTION_LEGS.SHARES_SCALED, tx.getShares())
                                .set(TRANSACTION_LEGS.NOTE, tx.getNote()).set(TRANSACTION_LEGS.SOURCE, tx.getSource())
                                .set(TRANSACTION_LEGS.PP_UPDATED_AT, timestamp(tx.getUpdatedAt()))
                                .set(TRANSACTION_LEGS.RANK, 1 - existingRank).set(TRANSACTION_LEGS.VERSION, 0L).execute();
                int unitRank = 0;
                for (Transaction.Unit unit : tx.getUnits().toList())
                {
                    database.insertInto(TRANSACTION_UNITS).set(TRANSACTION_UNITS.ID, UUID.randomUUID())
                                    .set(TRANSACTION_UNITS.TRANSACTION_LEG_ID, legId)
                                    .set(TRANSACTION_UNITS.UNIT_TYPE, unit.getType().name())
                                    .set(TRANSACTION_UNITS.RANK, unitRank++)
                                    .set(TRANSACTION_UNITS.AMOUNT_CURRENCY_CODE, unit.getAmount().getCurrencyCode())
                                    .set(TRANSACTION_UNITS.AMOUNT_MINOR, unit.getAmount().getAmount())
                                    .set(TRANSACTION_UNITS.FOREX_CURRENCY_CODE,
                                                    unit.getForex() == null ? null : unit.getForex().getCurrencyCode())
                                    .set(TRANSACTION_UNITS.FOREX_AMOUNT_MINOR,
                                                    unit.getForex() == null ? null : unit.getForex().getAmount())
                                    .set(TRANSACTION_UNITS.EXCHANGE_RATE, unit.getExchangeRate()).execute();
                    units++;
                }
                seen.put(stored.transaction(), Boolean.TRUE);
                seen.put(added.transaction(), Boolean.TRUE);
                legs++;
                accountTransfers++;
                continue;
            }
            if (existingLegs == eventLegs.size())
            {
                eventLegs.forEach(leg -> seen.put(leg.transaction(), Boolean.TRUE));
                continue;
            }

            if (transaction.getCrossEntry() instanceof BuySellEntry)
                buySell++;
            else if (transaction.getCrossEntry() instanceof AccountTransferEntry)
                accountTransfers++;
            else if (transaction.getCrossEntry() instanceof PortfolioTransferEntry)
                portfolioTransfers++;
            else
                standalone++;

            var shape = eventLegs.stream().map(leg -> new EconomicEventValidator.Leg(
                            leg.transaction() instanceof AccountTransaction ? "ACCOUNT" : "PORTFOLIO", //$NON-NLS-1$ //$NON-NLS-2$
                            ppType(leg.transaction()), leg.transaction().getSecurity() == null ? null
                                            : leg.transaction().getSecurity().getUUID(),
                            leg.transaction().getShares())).toList();
            validator.validate(eventType, shape);

            UUID eventId = UUID.randomUUID();
            database.insertInto(ECONOMIC_EVENTS).set(ECONOMIC_EVENTS.ID, eventId)
                            .set(ECONOMIC_EVENTS.WORKSPACE_ID, workspaceId).set(ECONOMIC_EVENTS.EVENT_TYPE, eventType)
                            .set(ECONOMIC_EVENTS.EVENT_TIME, eventLegs.getFirst().transaction().getDateTime())
                            .set(ECONOMIC_EVENTS.RANK, eventRank + events).set(ECONOMIC_EVENTS.VERSION, 0L).execute();

            for (int legRank = 0; legRank < eventLegs.size(); legRank++)
            {
                Owned leg = eventLegs.get(legRank);
                Transaction tx = leg.transaction();
                if (seen.put(tx, Boolean.TRUE) != null)
                    throw new IllegalArgumentException("PP transaction belongs to multiple economic events: " + tx.getUUID()); //$NON-NLS-1$
                UUID legId = UUID.randomUUID();
                boolean account = tx instanceof AccountTransaction;
                UUID ownerId = account ? accountIds.get(leg.owner()) : portfolioIds.get(leg.owner());
                if (ownerId == null)
                    throw new IllegalArgumentException("Transaction owner is outside the imported client: " + tx.getUUID()); //$NON-NLS-1$
                UUID securityId = tx.getSecurity() == null ? null : securityIds.get(tx.getSecurity());
                if (tx.getSecurity() != null && securityId == null)
                    throw new IllegalArgumentException("Transaction security is outside the imported client: " + tx.getUUID()); //$NON-NLS-1$
                database.insertInto(TRANSACTION_LEGS).set(TRANSACTION_LEGS.ID, legId)
                                .set(TRANSACTION_LEGS.WORKSPACE_ID, workspaceId).set(TRANSACTION_LEGS.EVENT_ID, eventId)
                                .set(TRANSACTION_LEGS.PP_EXTERNAL_ID, tx.getUUID())
                                .set(TRANSACTION_LEGS.LEG_KIND, account ? "ACCOUNT" : "PORTFOLIO") //$NON-NLS-1$ //$NON-NLS-2$
                                .set(TRANSACTION_LEGS.LEG_ROLE, legRole(eventType, account, legRank))
                                .set(TRANSACTION_LEGS.PP_TRANSACTION_TYPE, ppType(tx))
                                .set(TRANSACTION_LEGS.ACCOUNT_ID, account ? ownerId : null)
                                .set(TRANSACTION_LEGS.INVESTMENT_PORTFOLIO_ID, account ? null : ownerId)
                                .set(TRANSACTION_LEGS.TRANSACTION_TIME, tx.getDateTime())
                                .set(TRANSACTION_LEGS.EX_DATE_TIME,
                                                account ? ((AccountTransaction) tx).getExDate() : null)
                                .set(TRANSACTION_LEGS.CURRENCY_CODE, tx.getCurrencyCode())
                                .set(TRANSACTION_LEGS.AMOUNT_MINOR, tx.getAmount())
                                .set(TRANSACTION_LEGS.SECURITY_ID, securityId)
                                .set(TRANSACTION_LEGS.SHARES_SCALED, tx.getShares()).set(TRANSACTION_LEGS.NOTE, tx.getNote())
                                .set(TRANSACTION_LEGS.SOURCE, tx.getSource())
                                .set(TRANSACTION_LEGS.PP_UPDATED_AT, timestamp(tx.getUpdatedAt()))
                                .set(TRANSACTION_LEGS.RANK, legRank).set(TRANSACTION_LEGS.VERSION, 0L).execute();

                int unitRank = 0;
                for (Transaction.Unit unit : tx.getUnits().toList())
                {
                    database.insertInto(TRANSACTION_UNITS).set(TRANSACTION_UNITS.ID, UUID.randomUUID())
                                    .set(TRANSACTION_UNITS.TRANSACTION_LEG_ID, legId)
                                    .set(TRANSACTION_UNITS.UNIT_TYPE, unit.getType().name())
                                    .set(TRANSACTION_UNITS.RANK, unitRank++)
                                    .set(TRANSACTION_UNITS.AMOUNT_CURRENCY_CODE, unit.getAmount().getCurrencyCode())
                                    .set(TRANSACTION_UNITS.AMOUNT_MINOR, unit.getAmount().getAmount())
                                    .set(TRANSACTION_UNITS.FOREX_CURRENCY_CODE,
                                                    unit.getForex() == null ? null : unit.getForex().getCurrencyCode())
                                    .set(TRANSACTION_UNITS.FOREX_AMOUNT_MINOR,
                                                    unit.getForex() == null ? null : unit.getForex().getAmount())
                                    .set(TRANSACTION_UNITS.EXCHANGE_RATE, unit.getExchangeRate()).execute();
                    units++;
                }
                legs++;
            }
            events++;
        }

        if (seen.size() != source.size())
            throw new IllegalArgumentException("Transaction import did not represent every PP transaction exactly once"); //$NON-NLS-1$
        return new TransactionImportReport(events, legs, units, buySell, accountTransfers, portfolioTransfers,
                        standalone);
    }

    private static String ppType(Transaction transaction)
    {
        return transaction instanceof AccountTransaction account ? account.getType().name()
                        : ((PortfolioTransaction) transaction).getType().name();
    }

    private static String normalizedType(Transaction transaction)
    {
        if (transaction instanceof PortfolioTransaction portfolio)
            return portfolio.getType().name();
        return switch (((AccountTransaction) transaction).getType())
        {
            case REMOVAL -> "WITHDRAWAL"; //$NON-NLS-1$
            case DIVIDENDS -> "DIVIDEND"; //$NON-NLS-1$
            case TRANSFER_IN, TRANSFER_OUT, BUY, SELL -> throw new IllegalArgumentException(
                            "Cross-entry transaction is missing its CrossEntry: " + transaction.getUUID()); //$NON-NLS-1$
            default -> ((AccountTransaction) transaction).getType().name();
        };
    }

    private static String legRole(String eventType, boolean account, int rank)
    {
        if ("BUY".equals(eventType) || "SELL".equals(eventType)) //$NON-NLS-1$ //$NON-NLS-2$
            return account ? "CASH" : "SECURITY"; //$NON-NLS-1$ //$NON-NLS-2$
        if (eventType.endsWith("TRANSFER")) //$NON-NLS-1$
            return rank == 0 ? "SOURCE" : "DESTINATION"; //$NON-NLS-1$ //$NON-NLS-2$
        return "STANDALONE"; //$NON-NLS-1$
    }

    private void insertPrice(UUID securityId, java.time.LocalDate date, String kind, long value, Long high, Long low,
                    Long volume, String provider)
    {
        database.insertInto(SECURITY_PRICES).set(SECURITY_PRICES.ID, UUID.randomUUID())
                        .set(SECURITY_PRICES.SECURITY_ID, securityId).set(SECURITY_PRICES.PRICE_DATE, date)
                        .set(SECURITY_PRICES.PRICE_KIND, kind).set(SECURITY_PRICES.PRICE_SCALED, value)
                        .set(SECURITY_PRICES.HIGH_SCALED, high).set(SECURITY_PRICES.LOW_SCALED, low)
                        .set(SECURITY_PRICES.VOLUME, volume).set(SECURITY_PRICES.PROVIDER_ID, provider)
                        .set(SECURITY_PRICES.VERSION, 0L).execute();
    }

    private static Long available(long value)
    {
        return value == LatestSecurityPrice.NOT_AVAILABLE ? null : value;
    }

    private static OffsetDateTime timestamp(java.time.Instant value)
    {
        return value == null ? null : value.atOffset(ZoneOffset.UTC);
    }

    ClientInfo client(UUID workspaceId, String baseCurrency)
    {
        return new ClientInfo(baseCurrency, Client.CURRENT_VERSION,
                        database.fetchCount(ACCOUNTS, ACCOUNTS.WORKSPACE_ID.eq(workspaceId)),
                        database.fetchCount(INVESTMENT_PORTFOLIOS, INVESTMENT_PORTFOLIOS.WORKSPACE_ID.eq(workspaceId)),
                        database.fetchCount(SECURITIES, SECURITIES.WORKSPACE_ID.eq(workspaceId)));
    }

    List<AccountInfo> accounts(UUID workspaceId)
    {
        return database.selectFrom(ACCOUNTS).where(ACCOUNTS.WORKSPACE_ID.eq(workspaceId)).orderBy(ACCOUNTS.RANK)
                        .fetch(r -> {
                            long balance = database.selectFrom(TRANSACTION_LEGS)
                                            .where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId))
                                            .and(TRANSACTION_LEGS.ACCOUNT_ID.eq(r.getId()))
                                            .and(TRANSACTION_LEGS.TRANSACTION_TIME
                                                            .le(java.time.LocalDateTime.now()))
                                            .fetch().stream().mapToLong(transaction -> isDebit(
                                                            transaction.getPpTransactionType())
                                                                            ? -transaction.getAmountMinor()
                                                                            : transaction.getAmountMinor())
                                            .sum();
                            return new AccountInfo(r.getId().toString(), r.getName(), r.getCurrencyCode(),
                                            BigDecimal.valueOf(balance, Values.Amount.precision()));
                        });
    }

    private static boolean isDebit(String type)
    {
        return switch (type)
        {
            case "REMOVAL", "INTEREST_CHARGE", "FEES", "TAXES", "BUY", "TRANSFER_OUT" -> true; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            default -> false;
        };
    }

    List<PortfolioInfo> portfolios(UUID workspaceId)
    {
        var a = ACCOUNTS.as("reference_account"); //$NON-NLS-1$
        return database.select(INVESTMENT_PORTFOLIOS.ID, INVESTMENT_PORTFOLIOS.NAME,
                        INVESTMENT_PORTFOLIOS.REFERENCE_ACCOUNT_ID, a.NAME).from(INVESTMENT_PORTFOLIOS)
                        .leftJoin(a).on(a.ID.eq(INVESTMENT_PORTFOLIOS.REFERENCE_ACCOUNT_ID))
                        .where(INVESTMENT_PORTFOLIOS.WORKSPACE_ID.eq(workspaceId)).orderBy(INVESTMENT_PORTFOLIOS.RANK)
                        .fetch(r -> new PortfolioInfo(r.get(INVESTMENT_PORTFOLIOS.ID).toString(),
                                        r.get(INVESTMENT_PORTFOLIOS.NAME),
                                        r.get(INVESTMENT_PORTFOLIOS.REFERENCE_ACCOUNT_ID) == null ? null
                                                        : r.get(INVESTMENT_PORTFOLIOS.REFERENCE_ACCOUNT_ID).toString(),
                                        r.get(a.NAME)));
    }

    List<SecurityInfo> securities(UUID workspaceId)
    {
        return database.selectFrom(SECURITIES).where(SECURITIES.WORKSPACE_ID.eq(workspaceId)).orderBy(SECURITIES.RANK)
                        .fetch(r -> new SecurityInfo(r.getId().toString(), r.getName(), r.getIsin(), r.getWkn(),
                                        r.getTickerSymbol(), r.getCurrencyCode()));
    }

    ApiDtos.SecurityTablePage<SecurityInfo> securities(UUID workspaceId, SecurityTableQuery query)
    {
        var predicate = SECURITIES.WORKSPACE_ID.eq(workspaceId);
        if (!query.search().isEmpty())
        {
            var term = query.search();
            predicate = predicate.and(SECURITIES.NAME.containsIgnoreCase(term)
                            .or(SECURITIES.TICKER_SYMBOL.containsIgnoreCase(term))
                            .or(SECURITIES.ISIN.containsIgnoreCase(term))
                            .or(SECURITIES.WKN.containsIgnoreCase(term))
                            .or(SECURITIES.CURRENCY_CODE.containsIgnoreCase(term)));
        }
        var field = org.jooq.impl.DSL.lower(switch (query.sort())
        {
            case NAME -> SECURITIES.NAME;
            case TICKER -> SECURITIES.TICKER_SYMBOL;
            case ISIN -> SECURITIES.ISIN;
            case CURRENCY -> SECURITIES.CURRENCY_CODE;
        });
        var sort = query.direction() == TransactionSort.Direction.ASC ? field.asc() : field.desc();
        int total = database.fetchCount(SECURITIES, predicate);
        var rows = database.selectFrom(SECURITIES).where(predicate)
                        .orderBy(sort.nullsLast(), SECURITIES.ID).limit(query.size()).offset(query.offset())
                        .fetch(r -> new SecurityInfo(r.getId().toString(), r.getName(), r.getIsin(), r.getWkn(),
                                        r.getTickerSymbol(), r.getCurrencyCode()));
        return query.result(rows, total);
    }

    List<StoredSecurityPrice> prices(UUID workspaceId, UUID securityId)
    {
        var security = database.select(SECURITIES.CURRENCY_CODE).from(SECURITIES)
                        .where(SECURITIES.WORKSPACE_ID.eq(workspaceId)).and(SECURITIES.ID.eq(securityId)).fetchOne();
        if (security == null)
            throw new ResourceNotFoundException("Security not found: " + securityId); //$NON-NLS-1$
        String currency = security.value1();
        return database.selectFrom(SECURITY_PRICES).where(SECURITY_PRICES.SECURITY_ID.eq(securityId))
                        .orderBy(SECURITY_PRICES.PRICE_DATE.desc(), SECURITY_PRICES.PRICE_KIND)
                        .fetch(r -> new StoredSecurityPrice(r.getId().toString(), r.getPriceDate(), r.getPriceKind(),
                                        price(r.getPriceScaled(), currency), price(r.getHighScaled(), currency),
                                        price(r.getLowScaled(), currency), r.getVolume(), r.getProviderId()));
    }

    Map<String, QuoteRefreshPause> quoteRefreshPauses(UUID workspaceId)
    {
        return database.select(SECURITIES.PP_EXTERNAL_ID, SECURITIES.NAME, QuoteRefreshPause.REASON,
                        QuoteRefreshPause.REVIEW_ON).from(SECURITIES)
                        .where(SECURITIES.WORKSPACE_ID.eq(workspaceId)).and(QuoteRefreshPause.PAUSED.isTrue())
                        .fetchMap(SECURITIES.PP_EXTERNAL_ID, row -> new QuoteRefreshPause(row.value1(), row.value2(),
                                        row.value3(), row.value4()));
    }

    Map<String, PriceObservation> latestPriceObservations(UUID workspaceId)
    {
        // Read one observation per security through ix_security_prices_security_date. Fetching the
        // complete quote history here makes even a cached overview/performance request scale with it.
        var latest = org.jooq.impl.DSL.lateral(database
                        .select(SECURITY_PRICES.PRICE_DATE, SECURITY_PRICES.OBSERVED_AT,
                                        SECURITY_PRICES.PROVIDER_ID, SECURITY_PRICES.PRICE_KIND)
                        .from(SECURITY_PRICES).where(SECURITY_PRICES.SECURITY_ID.eq(SECURITIES.ID))
                        .orderBy(SECURITY_PRICES.PRICE_DATE.desc(), SECURITY_PRICES.PRICE_KIND.desc())
                        .limit(1)).asTable("latest_observation"); //$NON-NLS-1$
        var date = latest.field(SECURITY_PRICES.PRICE_DATE);
        var observedAt = latest.field(SECURITY_PRICES.OBSERVED_AT);
        var provider = latest.field(SECURITY_PRICES.PROVIDER_ID);
        var kind = latest.field(SECURITY_PRICES.PRICE_KIND);
        Map<String, PriceObservation> answer = new HashMap<>();
        database.select(SECURITIES.PP_EXTERNAL_ID, date, observedAt, provider, kind)
                        .from(SECURITIES).join(latest).on(org.jooq.impl.DSL.trueCondition())
                        .where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                        .forEach(row -> answer.put(row.get(SECURITIES.PP_EXTERNAL_ID),
                                        new PriceObservation(row.get(SECURITIES.PP_EXTERNAL_ID), row.get(date),
                                                        instant(row.get(observedAt)), row.get(provider), row.get(kind))));
        return Map.copyOf(answer);
    }

    private static PriceValue price(Long scaled, String currency)
    {
        return scaled == null ? null : new PriceValue(BigDecimal.valueOf(scaled, Values.Quote.precision()), currency);
    }

    private static Instant instant(OffsetDateTime value)
    {
        return value == null ? null : value.toInstant();
    }
}
