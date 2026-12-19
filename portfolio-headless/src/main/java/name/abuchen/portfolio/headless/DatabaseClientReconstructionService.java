package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Accounts.ACCOUNTS;
import static name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;
import static name.abuchen.portfolio.headless.db.tables.InvestmentPortfolios.INVESTMENT_PORTFOLIOS;
import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;
import static name.abuchen.portfolio.headless.db.tables.SecurityPrices.SECURITY_PRICES;
import static name.abuchen.portfolio.headless.db.tables.SecurityProperties.SECURITY_PROPERTIES;
import static name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;
import static name.abuchen.portfolio.headless.db.tables.TransactionUnits.TRANSACTION_UNITS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES;
import static name.abuchen.portfolio.headless.db.tables.Classifications.CLASSIFICATIONS;
import static name.abuchen.portfolio.headless.db.tables.ClassificationAssignments.CLASSIFICATION_ASSIGNMENTS;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

import org.jooq.DSLContext;
import org.jooq.Result;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import name.abuchen.portfolio.headless.db.tables.records.TransactionLegsRecord;
import name.abuchen.portfolio.headless.db.tables.records.TransactionUnitsRecord;
import name.abuchen.portfolio.headless.db.tables.records.ClassificationsRecord;
import name.abuchen.portfolio.headless.db.tables.records.SecuritiesRecord;
import name.abuchen.portfolio.headless.db.tables.records.SecurityPropertiesRecord;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransferEntry;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientReconstruction;
import name.abuchen.portfolio.model.LatestSecurityPrice;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.PortfolioTransferEntry;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.model.SecurityProperty;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.Classification.Assignment;
import name.abuchen.portfolio.model.InvestmentVehicle;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.money.Money;

@Service
class DatabaseClientReconstructionService
{
    record VersionedClient(long dataVersion, Client client) {}

    private record CacheKey(UUID workspaceId, long dataVersion) {}

    private static final Logger LOG = LoggerFactory.getLogger(DatabaseClientReconstructionService.class);

    private static final int CACHE_SIZE = 8;
    private static final int MAX_RECONSTRUCTION_ATTEMPTS = 3;

    private final DSLContext database;
    private final TransactionTemplate snapshotTransaction;
    private final TransactionTemplate revisionTransaction;
    private final Map<CacheKey, Client> cache = new LinkedHashMap<>(CACHE_SIZE, 0.75f, true)
    {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<CacheKey, Client> eldest)
        {
            return size() > CACHE_SIZE;
        }
    };
    private final Map<UUID, Long> invalidationGenerations = new HashMap<>();
    private static final class WorkspaceGuard
    {
        // Invalidation uses the monitor only; it must never wait for an in-progress reconstruction.
        private final ReentrantLock reconstruction = new ReentrantLock();
    }

    private final Map<UUID, WorkspaceGuard> workspaceGuards = new ConcurrentHashMap<>();
    private final AtomicLong coalescedReconstructionCount = new AtomicLong();
    private final AtomicLong reconstructionCount = new AtomicLong();
    private volatile Runnable beforeCacheInsert = () -> {};

    DatabaseClientReconstructionService(DSLContext database, PlatformTransactionManager transactions)
    {
        this.database = database;
        this.snapshotTransaction = new TransactionTemplate(transactions);
        this.snapshotTransaction.setReadOnly(true);
        this.snapshotTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.snapshotTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.revisionTransaction = new TransactionTemplate(transactions);
        this.revisionTransaction.setReadOnly(true);
        this.revisionTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Returns a shared cached Client. Callers must treat it as read-only and use
     * {@link name.abuchen.portfolio.model.ClientFactory#duplicate(Client)} before
     * any mutation.
     */
    Client reconstruct(UUID workspaceId, long dataVersion)
    {
        return reconstructVersioned(workspaceId, Long.valueOf(dataVersion)).client();
    }

    VersionedClient reconstructCurrent(UUID workspaceId)
    {
        return reconstructVersioned(workspaceId, null);
    }

    private VersionedClient reconstructVersioned(UUID workspaceId, Long requestedRevision)
    {
        var guard = workspaceGuards.computeIfAbsent(workspaceId, ignored -> new WorkspaceGuard());
        if (!guard.reconstruction.tryLock())
        {
            coalescedReconstructionCount.incrementAndGet();
            guard.reconstruction.lock();
        }
        try
        {
            // Waiters recheck the current revision/cache, including invalidations during the build.
            return reconstructLocked(workspaceId, requestedRevision, guard);
        }
        finally { guard.reconstruction.unlock(); }
    }

    private VersionedClient reconstructLocked(UUID workspaceId, Long requestedRevision, WorkspaceGuard workspaceGuard)
    {
        Long expectedRevision = requestedRevision;
        for (int attempt = 1; attempt <= MAX_RECONSTRUCTION_ATTEMPTS; attempt++)
        {
            long generation;
            synchronized (workspaceGuard)
            {
                long currentRevision = currentRevision(workspaceId);
                if (expectedRevision == null || currentRevision != expectedRevision)
                {
                    if (expectedRevision != null)
                        LOG.debug("Retrying workspace {} reconstruction: expected revision {}, observed revision {}", //$NON-NLS-1$
                                        workspaceId, expectedRevision, currentRevision);
                    expectedRevision = currentRevision;
                }
                CacheKey lookupKey = new CacheKey(workspaceId, expectedRevision);
                synchronized (cache)
                {
                    Client cached = cache.get(lookupKey);
                    if (cached != null)
                        return new VersionedClient(expectedRevision, cached);
                    generation = invalidationGenerations.getOrDefault(workspaceId, 0L);
                }
            }

            CacheKey key = new CacheKey(workspaceId, expectedRevision);
            Client client;
            try
            {
                long revision = expectedRevision;
                client = snapshotTransaction.execute(status -> reconstructRevision(workspaceId, revision));
            }
            catch (RevisionChangedException e)
            {
                LOG.debug("Retrying workspace {} reconstruction: expected revision {}, observed revision {}", //$NON-NLS-1$
                                workspaceId, expectedRevision, e.observedRevision);
                expectedRevision = e.observedRevision;
                continue;
            }

            beforeCacheInsert.run();
            long observedRevision;
            synchronized (workspaceGuard)
            {
                observedRevision = currentRevision(workspaceId);
                synchronized (cache)
                {
                    long observedGeneration = invalidationGenerations.getOrDefault(workspaceId, 0L);
                    if (observedRevision == expectedRevision && observedGeneration == generation)
                    {
                        cache.keySet().removeIf(existing -> existing.workspaceId().equals(workspaceId)
                                        && !existing.equals(key));
                        cache.put(key, client);
                        return new VersionedClient(expectedRevision, client);
                    }
                }
            }
            LOG.debug("Retrying workspace {} reconstruction: expected revision {}, observed revision {}", //$NON-NLS-1$
                            workspaceId, expectedRevision, observedRevision);
            expectedRevision = observedRevision;
        }

        throw new WorkspaceRevisionConflictException(
                        "The workspace changed repeatedly during reconstruction; retry the request"); //$NON-NLS-1$
    }

    private Client reconstructRevision(UUID workspaceId, long dataVersion)
    {
        var workspace = database.selectFrom(WORKSPACES).where(WORKSPACES.ID.eq(workspaceId))
                        .and(WORKSPACES.STORAGE_MODE.eq("DATABASE")).fetchOne(); //$NON-NLS-1$
        if (workspace == null)
            throw new ResourceNotFoundException("Database workspace not found: " + workspaceId); //$NON-NLS-1$
        if (workspace.getDataVersion() != dataVersion)
            throw new RevisionChangedException(workspace.getDataVersion());

        Client client = new Client();
        client.setBaseCurrency(workspace.getBaseCurrency());

        Map<UUID, Account> accounts = reconstructAccounts(workspaceId, client);
        Map<UUID, Security> securities = reconstructSecurities(workspaceId, client);
        Map<UUID, Portfolio> portfolios = reconstructPortfolios(workspaceId, client, accounts);
        reconstructPrices(workspaceId, securities);
        reconstructTransactions(workspaceId, accounts, portfolios, securities);
        reconstructTaxonomies(workspaceId, client, accounts, securities);
        DatabaseClientReconstructionValidator.validate(database, workspaceId, client);

        reconstructionCount.incrementAndGet();
        return client;
    }

    private long currentRevision(UUID workspaceId)
    {
        return revisionTransaction.execute(status -> {
            var workspace = database.select(WORKSPACES.DATA_VERSION).from(WORKSPACES)
                            .where(WORKSPACES.ID.eq(workspaceId)).and(WORKSPACES.STORAGE_MODE.eq("DATABASE")) //$NON-NLS-1$
                            .fetchOne();
            if (workspace == null)
                throw new ResourceNotFoundException("Database workspace not found: " + workspaceId); //$NON-NLS-1$
            return workspace.value1();
        });
    }

    long reconstructionCount()
    {
        return reconstructionCount.get();
    }

    long coalescedReconstructionCount()
    {
        return coalescedReconstructionCount.get();
    }

    void invalidate(UUID workspaceId)
    {
        var workspaceGuard = workspaceGuards.computeIfAbsent(workspaceId, ignored -> new WorkspaceGuard());
        synchronized (workspaceGuard)
        {
            synchronized (cache)
            {
                cache.keySet().removeIf(key -> key.workspaceId().equals(workspaceId));
                invalidationGenerations.merge(workspaceId, 1L, Long::sum);
            }
        }
    }

    void beforeCacheInsert(Runnable hook)
    {
        beforeCacheInsert = hook == null ? () -> {} : hook;
    }

    private static final class RevisionChangedException extends RuntimeException
    {
        private static final long serialVersionUID = 1L;
        private final long observedRevision;

        private RevisionChangedException(long observedRevision)
        {
            this.observedRevision = observedRevision;
        }
    }

    private Map<UUID, Account> reconstructAccounts(UUID workspaceId, Client client)
    {
        Map<UUID, Account> answer = new HashMap<>();
        database.selectFrom(ACCOUNTS).where(ACCOUNTS.WORKSPACE_ID.eq(workspaceId)).orderBy(ACCOUNTS.RANK)
                        .forEach(row -> {
                            Account account = ClientReconstruction.account(row.getPpExternalId(), row.getName());
                            account.setCurrencyCode(row.getCurrencyCode());
                            account.setNote(row.getNote());
                            account.setRetired(row.getRetired());
                            account.setUpdatedAt(instant(row.getPpUpdatedAt()));
                            client.addAccount(account);
                            answer.put(row.getId(), account);
                        });
        return answer;
    }

    private Map<UUID, Security> reconstructSecurities(UUID workspaceId, Client client)
    {
        Map<UUID, Security> answer = new HashMap<>();
        List<SecuritiesRecord> rows = database.selectFrom(SECURITIES).where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                        .orderBy(SECURITIES.RANK).fetch();
        Map<UUID, Result<SecurityPropertiesRecord>> propertiesBySecurity = rows.isEmpty() ? Map.of()
                        : database.selectFrom(SECURITY_PROPERTIES)
                                        .where(SECURITY_PROPERTIES.SECURITY_ID.in(rows.stream()
                                                        .map(SecuritiesRecord::getId).toList()))
                                        .orderBy(SECURITY_PROPERTIES.SECURITY_ID, SECURITY_PROPERTIES.RANK)
                                        .fetchGroups(SECURITY_PROPERTIES.SECURITY_ID);
        for (SecuritiesRecord row : rows)
        {
            Security security = ClientReconstruction.security(row.getPpExternalId());
            security.setOnlineId(row.getOnlineId());
            security.setName(row.getName());
            security.setCurrencyCode(row.getCurrencyCode());
            security.setTargetCurrencyCode(row.getTargetCurrencyCode());
            security.setNote(row.getNote());
            security.setIsin(row.getIsin());
            security.setWkn(row.getWkn());
            security.setTickerSymbol(row.getTickerSymbol());
            security.setCalendar(row.getCalendar());
            security.setRetired(row.getRetired());
            security.setFeed(row.getHistoricalFeedId());
            security.setFeedURL(row.getHistoricalFeedUrl());
            security.setLatestFeed(row.getLatestFeedId());
            security.setLatestFeedURL(row.getLatestFeedUrl());
            Result<SecurityPropertiesRecord> properties = propertiesBySecurity.get(row.getId());
            if (properties != null)
                properties.forEach(property -> security.addProperty(new SecurityProperty(SecurityProperty.Type
                                .valueOf(property.getPropertyType()), property.getPropertyName(),
                                property.getPropertyValue())));
            security.setUpdatedAt(instant(row.getPpUpdatedAt()));
            client.addSecurity(security);
            answer.put(row.getId(), security);
        }
        return answer;
    }

    private Map<UUID, Portfolio> reconstructPortfolios(UUID workspaceId, Client client, Map<UUID, Account> accounts)
    {
        Map<UUID, Portfolio> answer = new HashMap<>();
        database.selectFrom(INVESTMENT_PORTFOLIOS).where(INVESTMENT_PORTFOLIOS.WORKSPACE_ID.eq(workspaceId))
                        .orderBy(INVESTMENT_PORTFOLIOS.RANK).forEach(row -> {
                            Portfolio portfolio = ClientReconstruction.portfolio(row.getPpExternalId(), row.getName());
                            portfolio.setNote(row.getNote());
                            portfolio.setRetired(row.getRetired());
                            if (row.getReferenceAccountId() != null)
                                portfolio.setReferenceAccount(required(accounts, row.getReferenceAccountId(), "account")); //$NON-NLS-1$
                            portfolio.setUpdatedAt(instant(row.getPpUpdatedAt()));
                            client.addPortfolio(portfolio);
                            answer.put(row.getId(), portfolio);
                        });
        return answer;
    }

    private void reconstructPrices(UUID workspaceId, Map<UUID, Security> securities)
    {
        database.select(SECURITY_PRICES.fields()).from(SECURITY_PRICES).join(SECURITIES)
                        .on(SECURITIES.ID.eq(SECURITY_PRICES.SECURITY_ID)).where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                        .orderBy(SECURITY_PRICES.SECURITY_ID, SECURITY_PRICES.PRICE_DATE, SECURITY_PRICES.PRICE_KIND)
                        .fetchInto(SECURITY_PRICES).forEach(row -> {
                            Security security = required(securities, row.getSecurityId(), "security"); //$NON-NLS-1$
                            if ("HISTORICAL".equals(row.getPriceKind())) //$NON-NLS-1$
                                security.addPrice(new SecurityPrice(row.getPriceDate(), row.getPriceScaled()));
                            else
                                security.setLatest(new LatestSecurityPrice(row.getPriceDate(), row.getPriceScaled(),
                                                available(row.getHighScaled()), available(row.getLowScaled()),
                                                available(row.getVolume())));
                        });
    }

    private void reconstructTransactions(UUID workspaceId, Map<UUID, Account> accounts,
                    Map<UUID, Portfolio> portfolios, Map<UUID, Security> securities)
    {
        Map<UUID, Result<TransactionLegsRecord>> legsByEvent = database.selectFrom(TRANSACTION_LEGS)
                        .where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId))
                        .orderBy(TRANSACTION_LEGS.EVENT_ID, TRANSACTION_LEGS.RANK).fetchGroups(TRANSACTION_LEGS.EVENT_ID);

        Set<UUID> legIds = new HashSet<>();
        legsByEvent.values().forEach(group -> group.forEach(leg -> legIds.add(leg.getId())));
        Map<UUID, Result<TransactionUnitsRecord>> unitsByLeg = legIds.isEmpty() ? Map.of()
                        : database.selectFrom(TRANSACTION_UNITS).where(TRANSACTION_UNITS.TRANSACTION_LEG_ID.in(legIds))
                                        .orderBy(TRANSACTION_UNITS.TRANSACTION_LEG_ID, TRANSACTION_UNITS.RANK)
                                        .fetchGroups(TRANSACTION_UNITS.TRANSACTION_LEG_ID);

        database.selectFrom(ECONOMIC_EVENTS).where(ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId))
                        .orderBy(ECONOMIC_EVENTS.RANK).forEach(event -> {
                            List<TransactionLegsRecord> legRows = legsByEvent.getOrDefault(event.getId(),
                                            database.newResult(TRANSACTION_LEGS));
                            Map<Transaction, Instant> updatedAt = new HashMap<>();
                            List<Transaction> transactions = legRows.stream()
                                            .map(row -> reconstructTransaction(row, securities, unitsByLeg, updatedAt))
                                            .toList();
                            switch (event.getEventType())
                            {
                                case "BUY", "SELL" -> linkBuySell(legRows, transactions, accounts, portfolios); //$NON-NLS-1$ //$NON-NLS-2$
                                case "ACCOUNT_TRANSFER" -> linkAccountTransfer(legRows, transactions, accounts); //$NON-NLS-1$
                                case "PORTFOLIO_TRANSFER" -> linkPortfolioTransfer(legRows, transactions, portfolios); //$NON-NLS-1$
                                default -> insertStandalone(legRows, transactions, accounts, portfolios);
                            }
                            transactions.forEach(transaction -> transaction.setUpdatedAt(updatedAt.get(transaction)));
                        });
    }

    private void reconstructTaxonomies(UUID workspaceId, Client client, Map<UUID, Account> accounts,
                    Map<UUID, Security> securities)
    {
        database.selectFrom(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(workspaceId)).orderBy(TAXONOMIES.RANK)
                        .forEach(row -> {
                            Taxonomy taxonomy = ClientReconstruction.taxonomy(row.getPpExternalId(), row.getName());
                            taxonomy.setSource(row.getSource());
                            taxonomy.setDimensions(TaxonomyDataJson.readStrings(row.getDimensions()));

                            List<ClassificationsRecord> rows = database.selectFrom(CLASSIFICATIONS)
                                            .where(CLASSIFICATIONS.WORKSPACE_ID.eq(workspaceId))
                                            .and(CLASSIFICATIONS.TAXONOMY_ID.eq(row.getId()))
                                            .orderBy(CLASSIFICATIONS.PARENT_CLASSIFICATION_ID.nullsFirst(), CLASSIFICATIONS.RANK)
                                            .fetch();
                            Map<UUID, ClassificationsRecord> byId = rows.stream()
                                            .collect(java.util.stream.Collectors.toMap(ClassificationsRecord::getId,
                                                            java.util.function.Function.identity()));
                            List<ClassificationsRecord> roots = rows.stream()
                                            .filter(item -> item.getParentClassificationId() == null).toList();
                            if (roots.size() != 1)
                                throw new IllegalStateException("Taxonomy must contain exactly one root: " + row.getPpExternalId()); //$NON-NLS-1$

                            Map<UUID, Classification> classifications = new HashMap<>();
                            Classification root = reconstructClassification(workspaceId, roots.getFirst(), byId,
                                            classifications, new java.util.HashSet<>());
                            if (classifications.size() != rows.size())
                                throw new IllegalStateException("Taxonomy contains unreachable classifications: " //$NON-NLS-1$
                                                + row.getPpExternalId());
                            taxonomy.setRootNode(root);
                            reconstructAssignments(workspaceId, classifications, accounts, securities);
                            if (AutomaticTaxonomy.ASSET_CLASS.key.equals(row.getManagedKey()))
                                deriveAssetClassAccountAssignments(classifications, accounts);
                            client.addTaxonomy(taxonomy);
                        });
    }

    /**
     * Accounts are intrinsically cash in the managed Asset Class read model.
     * Keep this derived rather than persisted: accounts need no classification
     * workflow, and export/reimport must not accumulate duplicate assignments.
     */
    private void deriveAssetClassAccountAssignments(Map<UUID, Classification> classifications,
                    Map<UUID, Account> accounts)
    {
        String cashId = AutomaticTaxonomy.ASSET_CLASS.externalId() + ":cash"; //$NON-NLS-1$
        Classification cash = classifications.values().stream().filter(value -> cashId.equals(value.getId()))
                        .findFirst().orElse(null);
        // Imported legacy/test taxonomies can carry the managed external ID but
        // predate the canonical standard tree. Leave those trees untouched.
        if (cash == null)
            return;

        // A managed taxonomy has deterministic account semantics. Discard any
        // stored/imported account placement from the reconstructed read model.
        classifications.values().forEach(classification -> classification.getAssignments()
                        .removeIf(assignment -> assignment.getInvestmentVehicle() instanceof Account));
        accounts.values().stream().sorted(java.util.Comparator.comparing(Account::getUUID)).forEach(account -> {
            Assignment assignment = new Assignment(account, Classification.ONE_HUNDRED_PERCENT);
            assignment.setRank(cash.getAssignments().size());
            assignment.setData(ClassificationMetadata.SOURCE_TYPE, "AUTO"); //$NON-NLS-1$
            cash.addAssignment(assignment);
        });
    }

    private Classification reconstructClassification(UUID workspaceId, ClassificationsRecord row,
                    Map<UUID, ClassificationsRecord> rows, Map<UUID, Classification> reconstructed,
                    java.util.Set<UUID> visiting)
    {
        if (!visiting.add(row.getId()))
            throw new IllegalStateException("Cycle in stored taxonomy classification tree"); //$NON-NLS-1$
        Classification parent = row.getParentClassificationId() == null ? null
                        : reconstructed.get(row.getParentClassificationId());
        if (row.getParentClassificationId() != null && parent == null)
            throw new IllegalStateException("Classification parent was not reconstructed first"); //$NON-NLS-1$
        Classification classification = new Classification(parent, row.getPpExternalId(), row.getName(), row.getColor());
        classification.setNote(row.getDescription());
        classification.setWeight(row.getWeightScaled());
        classification.setRank(row.getPpRank());
        ClientReconstruction.restoreClassificationData(classification, TaxonomyDataJson.read(row.getAuxiliaryData()));
        reconstructed.put(row.getId(), classification);

        rows.values().stream().filter(child -> row.getId().equals(child.getParentClassificationId()))
                        .sorted(java.util.Comparator.comparingInt(ClassificationsRecord::getRank)).forEach(child -> {
                            Classification value = reconstructClassification(workspaceId, child, rows, reconstructed, visiting);
                            classification.addChild(value);
                        });
        visiting.remove(row.getId());
        return classification;
    }

    private void reconstructAssignments(UUID workspaceId, Map<UUID, Classification> classifications,
                    Map<UUID, Account> accounts, Map<UUID, Security> securities)
    {
        database.selectFrom(CLASSIFICATION_ASSIGNMENTS)
                        .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId))
                        .and(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID.in(classifications.keySet()))
                        .orderBy(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID, CLASSIFICATION_ASSIGNMENTS.RANK)
                        .forEach(row -> {
                            Classification classification = required(classifications, row.getClassificationId(),
                                            "classification"); //$NON-NLS-1$
                            InvestmentVehicle vehicle = "ACCOUNT".equals(row.getTargetKind()) //$NON-NLS-1$
                                            ? required(accounts, row.getAccountId(), "account") //$NON-NLS-1$
                                            : required(securities, row.getSecurityId(), "security"); //$NON-NLS-1$
                            Assignment assignment = new Assignment(vehicle, row.getWeightScaled());
                            assignment.setRank(row.getPpRank());
                            Map<String, Object> data = TaxonomyDataJson.read(row.getAuxiliaryData());
                            data.put(ClassificationMetadata.SOURCE_TYPE, row.getSourceType());
                            if (row.getProvider() != null) data.put(ClassificationMetadata.PROVIDER, row.getProvider());
                            if (row.getProviderKey() != null) data.put(ClassificationMetadata.PROVIDER_KEY, row.getProviderKey());
                            if (row.getProviderVersion() != null) data.put(ClassificationMetadata.PROVIDER_VERSION, row.getProviderVersion());
                            if (row.getProviderQuality() != null) data.put(ClassificationMetadata.PROVIDER_QUALITY, row.getProviderQuality());
                            if (row.getExposureBasis() != null) data.put(ClassificationMetadata.EXPOSURE_BASIS, row.getExposureBasis());
                            if (row.getNormalizationVersion() != null) data.put(ClassificationMetadata.NORMALIZATION_VERSION,
                                            row.getNormalizationVersion());
                            if (row.getAsOfDate() != null) data.put(ClassificationMetadata.AS_OF_DATE, row.getAsOfDate().toString());
                            if (row.getLastRefreshedAt() != null) data.put(ClassificationMetadata.LAST_REFRESHED_AT, row.getLastRefreshedAt().toString());
                            ClientReconstruction.restoreAssignmentData(assignment, data);
                            classification.addAssignment(assignment);
                        });
    }

    private Transaction reconstructTransaction(TransactionLegsRecord row, Map<UUID, Security> securities,
                    Map<UUID, Result<TransactionUnitsRecord>> unitsByLeg, Map<Transaction, Instant> updatedAt)
    {
        Transaction transaction;
        if ("ACCOUNT".equals(row.getLegKind())) //$NON-NLS-1$
        {
            AccountTransaction account = ClientReconstruction.accountTransaction(row.getPpExternalId());
            account.setType(AccountTransaction.Type.valueOf(row.getPpTransactionType()));
            account.setExDate(row.getExDateTime());
            transaction = account;
        }
        else
        {
            PortfolioTransaction portfolio = ClientReconstruction.portfolioTransaction(row.getPpExternalId());
            portfolio.setType(PortfolioTransaction.Type.valueOf(row.getPpTransactionType()));
            transaction = portfolio;
        }
        transaction.setDateTime(row.getTransactionTime());
        transaction.setCurrencyCode(row.getCurrencyCode());
        transaction.setAmount(row.getAmountMinor());
        transaction.setShares(row.getSharesScaled());
        if (row.getSecurityId() != null)
            transaction.setSecurity(required(securities, row.getSecurityId(), "security")); //$NON-NLS-1$
        transaction.setNote(row.getNote());
        transaction.setSource(row.getSource());
        Result<TransactionUnitsRecord> units = unitsByLeg.get(row.getId());
        if (units != null)
            units.forEach(unit -> {
                var type = Transaction.Unit.Type.valueOf(unit.getUnitType());
                Money amount = Money.of(unit.getAmountCurrencyCode(), unit.getAmountMinor());
                if (unit.getForexCurrencyCode() == null)
                    transaction.addUnit(new Transaction.Unit(type, amount));
                else
                    transaction.addUnit(new Transaction.Unit(type, amount,
                                    Money.of(unit.getForexCurrencyCode(), unit.getForexAmountMinor()),
                                    unit.getExchangeRate()));
            });
        updatedAt.put(transaction, instant(row.getPpUpdatedAt()));
        return transaction;
    }

    private void linkBuySell(List<TransactionLegsRecord> rows, List<Transaction> transactions,
                    Map<UUID, Account> accounts, Map<UUID, Portfolio> portfolios)
    {
        int accountIndex = indexOfKind(rows, "ACCOUNT"); //$NON-NLS-1$
        int portfolioIndex = indexOfKind(rows, "PORTFOLIO"); //$NON-NLS-1$
        var entry = ClientReconstruction.buySell(required(portfolios, rows.get(portfolioIndex).getInvestmentPortfolioId(),
                        "portfolio"), (PortfolioTransaction) transactions.get(portfolioIndex), //$NON-NLS-1$
                        required(accounts, rows.get(accountIndex).getAccountId(), "account"), //$NON-NLS-1$
                        (AccountTransaction) transactions.get(accountIndex));
        entry.insert();
    }

    private void linkAccountTransfer(List<TransactionLegsRecord> rows, List<Transaction> transactions,
                    Map<UUID, Account> accounts)
    {
        int source = indexOfRole(rows, "SOURCE"); //$NON-NLS-1$
        int destination = indexOfRole(rows, "DESTINATION"); //$NON-NLS-1$
        AccountTransferEntry entry = ClientReconstruction.accountTransfer(
                        required(accounts, rows.get(source).getAccountId(), "account"), //$NON-NLS-1$
                        (AccountTransaction) transactions.get(source),
                        required(accounts, rows.get(destination).getAccountId(), "account"), //$NON-NLS-1$
                        (AccountTransaction) transactions.get(destination));
        entry.insert();
    }

    private void linkPortfolioTransfer(List<TransactionLegsRecord> rows, List<Transaction> transactions,
                    Map<UUID, Portfolio> portfolios)
    {
        int source = indexOfRole(rows, "SOURCE"); //$NON-NLS-1$
        int destination = indexOfRole(rows, "DESTINATION"); //$NON-NLS-1$
        PortfolioTransferEntry entry = ClientReconstruction.portfolioTransfer(
                        required(portfolios, rows.get(source).getInvestmentPortfolioId(), "portfolio"), //$NON-NLS-1$
                        (PortfolioTransaction) transactions.get(source),
                        required(portfolios, rows.get(destination).getInvestmentPortfolioId(), "portfolio"), //$NON-NLS-1$
                        (PortfolioTransaction) transactions.get(destination));
        entry.insert();
    }

    private void insertStandalone(List<TransactionLegsRecord> rows, List<Transaction> transactions,
                    Map<UUID, Account> accounts, Map<UUID, Portfolio> portfolios)
    {
        if (rows.size() != 1)
            throw new IllegalStateException("Standalone event must contain exactly one leg"); //$NON-NLS-1$
        TransactionLegsRecord row = rows.get(0);
        if (transactions.get(0) instanceof AccountTransaction accountTransaction)
            required(accounts, row.getAccountId(), "account").addTransaction(accountTransaction); //$NON-NLS-1$
        else
            required(portfolios, row.getInvestmentPortfolioId(), "portfolio") //$NON-NLS-1$
                            .addTransaction((PortfolioTransaction) transactions.get(0));
    }

    private static int indexOfKind(List<TransactionLegsRecord> rows, String kind)
    {
        for (int index = 0; index < rows.size(); index++)
            if (kind.equals(rows.get(index).getLegKind()))
                return index;
        throw new IllegalStateException("Missing transaction leg kind " + kind); //$NON-NLS-1$
    }

    private static int indexOfRole(List<TransactionLegsRecord> rows, String role)
    {
        for (int index = 0; index < rows.size(); index++)
            if (role.equals(rows.get(index).getLegRole()))
                return index;
        throw new IllegalStateException("Missing transaction leg role " + role); //$NON-NLS-1$
    }

    private static long available(Long value)
    {
        return value == null ? LatestSecurityPrice.NOT_AVAILABLE : value;
    }

    private static Instant instant(java.time.OffsetDateTime value)
    {
        return value == null ? null : value.withOffsetSameInstant(ZoneOffset.UTC).toInstant();
    }

    private static <T> T required(Map<UUID, T> values, UUID id, String kind)
    {
        T value = values.get(id);
        if (value == null)
            throw new IllegalStateException("Missing reconstructed " + kind + " " + id); //$NON-NLS-1$ //$NON-NLS-2$
        return value;
    }
}
