package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Accounts.ACCOUNTS;
import static name.abuchen.portfolio.headless.db.tables.ClassificationAssignments.CLASSIFICATION_ASSIGNMENTS;
import static name.abuchen.portfolio.headless.db.tables.Classifications.CLASSIFICATIONS;
import static name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;
import static name.abuchen.portfolio.headless.db.tables.InvestmentPortfolios.INVESTMENT_PORTFOLIOS;
import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;
import static name.abuchen.portfolio.headless.db.tables.SecurityClassificationStates.SECURITY_CLASSIFICATION_STATES;
import static name.abuchen.portfolio.headless.db.tables.SecurityPrices.SECURITY_PRICES;
import static name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES;
import static name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;
import static name.abuchen.portfolio.headless.db.tables.TransactionUnits.TRANSACTION_UNITS;
import static name.abuchen.portfolio.headless.db.tables.Users.USERS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.annotation.DirtiesContext;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransferEntry;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.Classification.Assignment;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientReconstruction;
import name.abuchen.portfolio.model.LatestSecurityPrice;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

@SpringBootTest
@Import(OidcTestConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CsvIncrementalPersistenceIntegrationTest extends PostgresIntegrationTest
{
    private static final LocalDate DATE = LocalDate.of(2026, 8, 1);

    @Autowired private DSLContext database;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private DatabasePortfolioRepository portfolios;
    @Autowired private AutomaticTaxonomyService taxonomies;
    @Autowired private ClassificationPersistenceService classifications;
    @Autowired private DatabaseCsvWorkspaceAccess access;
    @Autowired private DatabaseClientReconstructionService reconstruction;
    @Autowired private PortfolioExportService exports;
    @Autowired private DatabaseTransactionRepository transactions;

    @BeforeEach
    void reset()
    {
        database.deleteFrom(WORKSPACES).execute();
        database.deleteFrom(USERS).execute();
    }

    @AfterEach
    void clearSecurityContext()
    {
        SecurityContextHolder.clearContext();
    }

    @Test
    void appendsDepositInlineEntitiesAndOpeningBalanceWithoutReplacingExistingState() throws Exception
    {
        Fixture fixture = fixture();
        markClassificationState(fixture.workspaceId(), fixture.securityId());
        DatabaseCsvWorkspaceAccess.Snapshot snapshot = access.snapshot(fixture.workspaceId().toString());
        Identities beforeIds = identities(fixture.workspaceId());
        ClassificationRows beforeClassifications = classificationRows(fixture.workspaceId(), fixture.securityId());
        List<Map<String, Object>> beforePrices = priceRows(fixture.securityId());
        long beforeVersion = dataVersion(fixture.workspaceId());

        Account existing = account(snapshot.client(), fixture.accountExternalId());
        var deposit = new AccountTransaction(DATE.plusDays(3).atStartOfDay(), "EUR", //$NON-NLS-1$
                        Values.Amount.factorize(75), null, AccountTransaction.Type.DEPOSIT);
        deposit.setSource("bank.csv"); //$NON-NLS-1$
        deposit.setNote("CSV deposit"); //$NON-NLS-1$
        existing.addTransaction(deposit);

        Account createdAccount = new Account("Inline savings"); //$NON-NLS-1$
        createdAccount.setCurrencyCode("EUR"); //$NON-NLS-1$
        var opening = new AccountTransaction(DATE.minusDays(10).atStartOfDay(), "EUR", //$NON-NLS-1$
                        Values.Amount.factorize(500), null, AccountTransaction.Type.DEPOSIT);
        opening.setSource(CsvImportService.OPENING_BALANCE_SOURCE);
        createdAccount.addTransaction(opening);
        snapshot.client().addAccount(createdAccount);
        Portfolio createdPortfolio = new Portfolio("Inline portfolio"); //$NON-NLS-1$
        createdPortfolio.setReferenceAccount(createdAccount);
        snapshot.client().addPortfolio(createdPortfolio);

        Security createdSecurity = new Security("CSV Security", "US5949181045", "CSV.DE", null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        createdSecurity.setCurrencyCode("EUR"); //$NON-NLS-1$
        createdSecurity.addPrice(new SecurityPrice(DATE, Values.Quote.factorize(42)));
        createdSecurity.setLatest(new LatestSecurityPrice(DATE, Values.Quote.factorize(42)));
        snapshot.client().addSecurity(createdSecurity);

        var result = access.commit(fixture.workspaceId().toString(), snapshot.dataVersion(),
                        snapshot.classificationToken(), snapshot.client());
        assertThat(result.dataVersion()).isEqualTo(beforeVersion + 1);

        assertExistingIdsUnchanged(beforeIds, identities(fixture.workspaceId()));
        assertThat(classificationRows(fixture.workspaceId(), fixture.securityId())).isEqualTo(beforeClassifications);
        assertThat(priceRows(fixture.securityId())).isEqualTo(beforePrices);
        assertThat(database.fetchCount(ECONOMIC_EVENTS, ECONOMIC_EVENTS.WORKSPACE_ID.eq(fixture.workspaceId())))
                        .isEqualTo(beforeIds.events().size() + 2);
        assertThat(database.select(TRANSACTION_LEGS.PP_EXTERNAL_ID).from(TRANSACTION_LEGS)
                        .where(TRANSACTION_LEGS.WORKSPACE_ID.eq(fixture.workspaceId()))
                        .fetch(TRANSACTION_LEGS.PP_EXTERNAL_ID)).contains(deposit.getUUID(), opening.getUUID());

        Client reconstructed = reconstruction.reconstruct(fixture.workspaceId(), beforeVersion + 1);
        assertThat(account(reconstructed, createdAccount.getUUID()).getTransactions())
                        .extracting(AccountTransaction::getUUID).containsExactly(opening.getUUID());
        assertThat(portfolio(reconstructed, createdPortfolio.getUUID()).getReferenceAccount().getUUID())
                        .isEqualTo(createdAccount.getUUID());
        assertThat(security(reconstructed, createdSecurity.getUUID()).getPrices()).singleElement()
                        .satisfies(price -> assertThat(price.getValue()).isEqualTo(Values.Quote.factorize(42)));

        var exported = exports.export("Incremental CSV", reconstructed); //$NON-NLS-1$
        assertThat(exported.validation().calculationsMatch()).isTrue();
        java.nio.file.Path file = java.nio.file.Files.createTempFile("incremental-csv-", ".xml"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            java.nio.file.Files.write(file, exported.content());
            Client reloaded = name.abuchen.portfolio.model.ClientFactory.load(file.toFile(), null,
                            new org.eclipse.core.runtime.NullProgressMonitor());
            assertThat(allTransactionIds(reloaded)).contains(deposit.getUUID(), opening.getUUID());
            assertThat(reloaded.getTaxonomies()).hasSize(5);
            assertThat(security(reloaded, createdSecurity.getUUID()).getLatest().getValue())
                            .isEqualTo(Values.Quote.factorize(42));
        }
        finally
        {
            java.nio.file.Files.deleteIfExists(file);
        }
    }

    @Test
    void persistsBuyAndDetectedAccountTransferAsCanonicalEventsExactlyOnce() throws Exception
    {
        Fixture fixture = fixture();
        DatabaseCsvWorkspaceAccess.Snapshot snapshot = access.snapshot(fixture.workspaceId().toString());
        Account account = account(snapshot.client(), fixture.accountExternalId());
        Account other = account(snapshot.client(), fixture.otherAccountExternalId());
        Portfolio portfolio = portfolio(snapshot.client(), fixture.portfolioExternalId());
        Security security = security(snapshot.client(), fixture.securityExternalId());

        var buy = new BuySellEntry(portfolio, account);
        buy.setType(PortfolioTransaction.Type.BUY);
        buy.setDate(DATE.plusDays(4).atTime(12, 0));
        buy.setSecurity(security);
        buy.setShares(Values.Share.factorize(2));
        buy.setMonetaryAmount(Money.of("EUR", Values.Amount.factorize(200))); //$NON-NLS-1$
        buy.getPortfolioTransaction().addUnit(new Transaction.Unit(Transaction.Unit.Type.FEE,
                        Money.of("EUR", Values.Amount.factorize(1)))); //$NON-NLS-1$
        buy.insert();

        var transfer = new AccountTransferEntry(account, other);
        transfer.setDate(DATE.plusDays(5).atStartOfDay());
        transfer.setCurrencyCode("EUR"); //$NON-NLS-1$
        transfer.setAmount(Values.Amount.factorize(50));
        transfer.setSource("two-files.csv"); //$NON-NLS-1$
        transfer.insert();

        long version = snapshot.dataVersion();
        access.commit(fixture.workspaceId().toString(), version, snapshot.classificationToken(), snapshot.client());
        assertThat(dataVersion(fixture.workspaceId())).isEqualTo(version + 1);

        assertThat(eventLegs(fixture.workspaceId(), "BUY")).hasSize(2); //$NON-NLS-1$
        assertThat(eventLegs(fixture.workspaceId(), "ACCOUNT_TRANSFER")).hasSize(2); //$NON-NLS-1$
        assertThat(database.fetchCount(ECONOMIC_EVENTS, ECONOMIC_EVENTS.WORKSPACE_ID.eq(fixture.workspaceId())
                        .and(ECONOMIC_EVENTS.EVENT_TYPE.in("DEPOSIT", "WITHDRAWAL")))) //$NON-NLS-1$ //$NON-NLS-2$
                                        .isEqualTo(1);
        assertThat(database.fetchCount(TRANSACTION_UNITS,
                        TRANSACTION_UNITS.TRANSACTION_LEG_ID.in(database.select(TRANSACTION_LEGS.ID)
                                        .from(TRANSACTION_LEGS).where(TRANSACTION_LEGS.WORKSPACE_ID
                                                        .eq(fixture.workspaceId()))))).isOne();

        Client reconstructed = reconstruction.reconstruct(fixture.workspaceId(), version + 1);
        List<String> reconstructedIds = allTransactionIds(reconstructed);
        assertThat(reconstructedIds).contains(buy.getAccountTransaction().getUUID(),
                        buy.getPortfolioTransaction().getUUID(), transfer.getSourceTransaction().getUUID(),
                        transfer.getTargetTransaction().getUUID());
        assertThat(reconstructedIds.stream().filter(Set.of(buy.getAccountTransaction().getUUID(),
                        buy.getPortfolioTransaction().getUUID(), transfer.getSourceTransaction().getUUID(),
                        transfer.getTargetTransaction().getUUID())::contains)).hasSize(4);

        var exported = exports.export("CSV buy and transfer", reconstructed); //$NON-NLS-1$
        java.nio.file.Path file = java.nio.file.Files.createTempFile("incremental-csv-cross-", ".xml"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            java.nio.file.Files.write(file, exported.content());
            Client reloaded = name.abuchen.portfolio.model.ClientFactory.load(file.toFile(), null,
                            new org.eclipse.core.runtime.NullProgressMonitor());
            assertThat(allTransactionIds(reloaded)).contains(buy.getAccountTransaction().getUUID(),
                            buy.getPortfolioTransaction().getUUID(), transfer.getSourceTransaction().getUUID(),
                            transfer.getTargetTransaction().getUUID());
            Transaction reloadedBuy = reloaded.getPortfolios().stream().flatMap(value -> value.getTransactions().stream())
                            .filter(value -> value.getUUID().equals(buy.getPortfolioTransaction().getUUID()))
                            .findFirst().orElseThrow();
            assertThat(reloadedBuy.getCrossEntry()).isInstanceOf(BuySellEntry.class);
            assertThat(reloadedBuy.getUnits().toList()).singleElement()
                            .satisfies(unit -> assertThat(unit.getType()).isEqualTo(Transaction.Unit.Type.FEE));
            Transaction reloadedTransfer = reloaded.getAccounts().stream().flatMap(value -> value.getTransactions().stream())
                            .filter(value -> value.getUUID().equals(transfer.getSourceTransaction().getUUID()))
                            .findFirst().orElseThrow();
            assertThat(reloadedTransfer.getCrossEntry()).isInstanceOf(AccountTransferEntry.class);
            assertThat(reloaded.getTaxonomies()).hasSize(5);
        }
        finally
        {
            java.nio.file.Files.deleteIfExists(file);
        }
    }

    @Test
    void linksLaterCounterpartIntoExistingEventWithoutChangingIdentityTimestampOrExternalCashFlow() throws Exception
    {
        Fixture fixture = fixture();
        DatabaseCsvWorkspaceAccess.Snapshot first = access.snapshot(fixture.workspaceId().toString());
        Account source = account(first.client(), fixture.accountExternalId());
        var withdrawal = new AccountTransaction(DATE.plusDays(3).atTime(9, 0), "EUR", //$NON-NLS-1$
                        Values.Amount.factorize(100), null, AccountTransaction.Type.REMOVAL);
        withdrawal.setSource("outgoing.csv"); //$NON-NLS-1$
        withdrawal.setNote("savings transfer reference-12345"); //$NON-NLS-1$
        source.addTransaction(withdrawal);
        access.commit(fixture.workspaceId().toString(), first.dataVersion(), first.classificationToken(),
                        first.client());

        var stored = database.select(ECONOMIC_EVENTS.ID, ECONOMIC_EVENTS.IMPORTED_AT).from(ECONOMIC_EVENTS)
                        .join(TRANSACTION_LEGS).on(TRANSACTION_LEGS.EVENT_ID.eq(ECONOMIC_EVENTS.ID))
                        .where(TRANSACTION_LEGS.PP_EXTERNAL_ID.eq(withdrawal.getUUID())).fetchSingle();
        UUID originalEventId = stored.get(ECONOMIC_EVENTS.ID);
        OffsetDateTime originalImportedAt = stored.get(ECONOMIC_EVENTS.IMPORTED_AT);
        int eventCount = database.fetchCount(ECONOMIC_EVENTS,
                        ECONOMIC_EVENTS.WORKSPACE_ID.eq(fixture.workspaceId()));

        DatabaseCsvWorkspaceAccess.Snapshot second = access.snapshot(fixture.workspaceId().toString());
        Account reconstructedSource = account(second.client(), fixture.accountExternalId());
        Account target = account(second.client(), fixture.otherAccountExternalId());
        AccountTransaction existing = reconstructedSource.getTransactions().stream()
                        .filter(value -> withdrawal.getUUID().equals(value.getUUID())).findFirst().orElseThrow();
        var deposit = new AccountTransaction(DATE.plusDays(3).atTime(11, 0), "EUR", //$NON-NLS-1$
                        Values.Amount.factorize(100), null, AccountTransaction.Type.DEPOSIT);
        deposit.setSource("incoming.csv"); //$NON-NLS-1$
        deposit.setNote("reference-12345"); //$NON-NLS-1$
        ClientReconstruction.accountTransfer(reconstructedSource, existing, target, deposit);
        target.addTransaction(deposit);

        access.commit(fixture.workspaceId().toString(), second.dataVersion(), second.classificationToken(),
                        second.client());

        assertThat(database.fetchCount(ECONOMIC_EVENTS, ECONOMIC_EVENTS.WORKSPACE_ID.eq(fixture.workspaceId())))
                        .isEqualTo(eventCount);
        var linkedEvent = database.selectFrom(ECONOMIC_EVENTS).where(ECONOMIC_EVENTS.ID.eq(originalEventId))
                        .fetchSingle();
        assertThat(linkedEvent.getEventType()).isEqualTo("ACCOUNT_TRANSFER"); //$NON-NLS-1$
        assertThat(linkedEvent.getImportedAt()).isEqualTo(originalImportedAt);
        assertThat(database.select(TRANSACTION_LEGS.PP_EXTERNAL_ID, TRANSACTION_LEGS.SOURCE,
                        TRANSACTION_LEGS.NOTE).from(TRANSACTION_LEGS)
                        .where(TRANSACTION_LEGS.EVENT_ID.eq(originalEventId)).orderBy(TRANSACTION_LEGS.RANK).fetch())
                                        .extracting(row -> row.get(TRANSACTION_LEGS.PP_EXTERNAL_ID))
                                        .containsExactly(withdrawal.getUUID(), deposit.getUUID());
        assertThat(database.select(TRANSACTION_LEGS.SOURCE).from(TRANSACTION_LEGS)
                        .where(TRANSACTION_LEGS.EVENT_ID.eq(originalEventId)).fetch(TRANSACTION_LEGS.SOURCE))
                                        .containsExactlyInAnyOrder("outgoing.csv", "incoming.csv"); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(database.fetchCount(ECONOMIC_EVENTS, ECONOMIC_EVENTS.ID.eq(originalEventId)
                        .and(ECONOMIC_EVENTS.EVENT_TYPE.in("DEPOSIT", "WITHDRAWAL")))).isZero(); //$NON-NLS-1$ //$NON-NLS-2$

        Client reconstructed = reconstruction.reconstructCurrent(fixture.workspaceId()).client();
        Transaction linked = reconstructed.getAccounts().stream().flatMap(value -> value.getTransactions().stream())
                        .filter(value -> withdrawal.getUUID().equals(value.getUUID())).findFirst().orElseThrow();
        assertThat(linked.getCrossEntry()).isInstanceOf(AccountTransferEntry.class);
        var dto = transactions.transactions(fixture.workspaceId(), null, null, null, null, null, null, 0, 200)
                        .transactions().stream().filter(value -> originalEventId.toString().equals(value.id()))
                        .findFirst().orElseThrow();
        assertThat(dto.importedAt()).isEqualTo(originalImportedAt.toInstant());
    }

    @Test
    void noOpDoesNotAdvanceVersionAndClassificationOrMarketChangeRejectsStaleSession()
    {
        Fixture fixture = fixture();
        DatabaseCsvWorkspaceAccess.Snapshot noOp = access.snapshot(fixture.workspaceId().toString());
        access.commit(fixture.workspaceId().toString(), noOp.dataVersion(), noOp.classificationToken(), noOp.client());
        assertThat(dataVersion(fixture.workspaceId())).isEqualTo(noOp.dataVersion());

        DatabaseCsvWorkspaceAccess.Snapshot classificationStale = access.snapshot(fixture.workspaceId().toString());
        database.update(SECURITY_CLASSIFICATION_STATES).set(SECURITY_CLASSIFICATION_STATES.MESSAGE,
                        "classification changed").where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID //$NON-NLS-1$
                                        .eq(fixture.workspaceId())).and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID
                                                        .eq(fixture.securityId())).execute();
        addDeposit(classificationStale.client(), fixture.accountExternalId(), 25);
        assertThatThrownBy(() -> access.commit(fixture.workspaceId().toString(), classificationStale.dataVersion(),
                        classificationStale.classificationToken(), classificationStale.client()))
                                        .isInstanceOf(WorkspaceRevisionConflictException.class);

        DatabaseCsvWorkspaceAccess.Snapshot marketStale = access.snapshot(fixture.workspaceId().toString());
        long newPrice = Values.Quote.factorize(111);
        assertThat(access.commitLatestMarketData(marketStale,
                        List.of(new DatabasePortfolioRepository.LatestPriceUpdate(fixture.securityExternalId(),
                                        DATE.plusDays(10), newPrice, null, null, null)),
                        Set.of(fixture.securityExternalId()), Instant.parse("2026-08-11T12:00:00Z"), "YAHOO")) //$NON-NLS-1$ //$NON-NLS-2$
                                        .isTrue();
        addDeposit(marketStale.client(), fixture.accountExternalId(), 30);
        assertThatThrownBy(() -> access.commit(fixture.workspaceId().toString(), marketStale.dataVersion(),
                        marketStale.classificationToken(), marketStale.client()))
                                        .isInstanceOf(WorkspaceRevisionConflictException.class);
        assertThat(database.select(SECURITY_PRICES.PRICE_SCALED).from(SECURITY_PRICES)
                        .where(SECURITY_PRICES.SECURITY_ID.eq(fixture.securityId()))
                        .and(SECURITY_PRICES.PRICE_KIND.eq("LATEST")).fetchSingle(SECURITY_PRICES.PRICE_SCALED)) //$NON-NLS-1$
                                        .isEqualTo(newPrice);
    }

    @Test
    void failureRollsBackNewAccountsAndTransactionsAtomically()
    {
        Fixture fixture = fixture();
        DatabaseCsvWorkspaceAccess.Snapshot snapshot = access.snapshot(fixture.workspaceId().toString());
        long version = snapshot.dataVersion();
        int accountsBefore = database.fetchCount(ACCOUNTS, ACCOUNTS.WORKSPACE_ID.eq(fixture.workspaceId()));
        int eventsBefore = database.fetchCount(ECONOMIC_EVENTS, ECONOMIC_EVENTS.WORKSPACE_ID.eq(fixture.workspaceId()));

        Account created = new Account("Must roll back"); //$NON-NLS-1$
        created.setCurrencyCode("EUR"); //$NON-NLS-1$
        Security outsideClient = new Security("Outside", "US02079K3059", null, null); //$NON-NLS-1$ //$NON-NLS-2$
        outsideClient.setCurrencyCode("EUR"); //$NON-NLS-1$
        created.addTransaction(new AccountTransaction(DATE.plusDays(7).atStartOfDay(), "EUR", //$NON-NLS-1$
                        Values.Amount.factorize(10), outsideClient, AccountTransaction.Type.DIVIDENDS));
        snapshot.client().addAccount(created);

        assertThatThrownBy(() -> access.commit(fixture.workspaceId().toString(), version,
                        snapshot.classificationToken(), snapshot.client())).isInstanceOf(IllegalArgumentException.class);
        assertThat(database.fetchCount(ACCOUNTS, ACCOUNTS.WORKSPACE_ID.eq(fixture.workspaceId())))
                        .isEqualTo(accountsBefore);
        assertThat(database.fetchCount(ECONOMIC_EVENTS, ECONOMIC_EVENTS.WORKSPACE_ID.eq(fixture.workspaceId())))
                        .isEqualTo(eventsBefore);
        assertThat(dataVersion(fixture.workspaceId())).isEqualTo(version);
    }

    @Test
    void transactionPageMatchesClientModelForFiltersAndTotals()
    {
        UUID userId = user();
        authenticate(userId);
        Workspace workspace = workspaces.createDatabase(userId, "TX parity", "EUR"); //$NON-NLS-1$ //$NON-NLS-2$

        Client client = new Client();
        client.setBaseCurrency("EUR"); //$NON-NLS-1$
        Account cash = new Account("Cash"); //$NON-NLS-1$
        cash.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addAccount(cash);
        Account savings = new Account("Savings"); //$NON-NLS-1$
        savings.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addAccount(savings);
        Security security = new Security("Example ETF", "DE0000000001", "EXM.DE", null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        security.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addSecurity(security);
        Portfolio brokerage = new Portfolio("Brokerage"); //$NON-NLS-1$
        brokerage.setReferenceAccount(cash);
        client.addPortfolio(brokerage);

        LocalDateTime start = LocalDateTime.of(2026, 8, 1, 12, 0);
        BuySellEntry buy = new BuySellEntry(brokerage, cash);
        buy.setType(PortfolioTransaction.Type.BUY);
        buy.setDate(start);
        buy.setSecurity(security);
        buy.setShares(Values.Share.factorize(2));
        buy.setMonetaryAmount(Money.of("EUR", Values.Amount.factorize(23))); //$NON-NLS-1$
        buy.insert();
        buy.getPortfolioTransaction().addUnit(new Transaction.Unit(Transaction.Unit.Type.FEE,
                        Money.of("EUR", Values.Amount.factorize(1)))); //$NON-NLS-1$
        buy.getPortfolioTransaction().addUnit(new Transaction.Unit(Transaction.Unit.Type.TAX,
                        Money.of("EUR", Values.Amount.factorize(2)))); //$NON-NLS-1$

        cash.addTransaction(new AccountTransaction(start.plusDays(1), "EUR", Values.Amount.factorize(100), null, //$NON-NLS-1$
                        AccountTransaction.Type.DEPOSIT));
        cash.addTransaction(new AccountTransaction(start.plusDays(2), "EUR", Values.Amount.factorize(25), null, //$NON-NLS-1$
                        AccountTransaction.Type.REMOVAL));
        AccountTransaction dividend = new AccountTransaction(start.plusDays(3), "EUR", Values.Amount.factorize(8), //$NON-NLS-1$
                        security, AccountTransaction.Type.DIVIDENDS);
        dividend.addUnit(new Transaction.Unit(Transaction.Unit.Type.TAX,
                        Money.of("EUR", Values.Amount.factorize(2)))); //$NON-NLS-1$
        cash.addTransaction(dividend);

        AccountTransferEntry transfer = new AccountTransferEntry(cash, savings);
        transfer.setDate(start.plusDays(4));
        transfer.setCurrencyCode("EUR"); //$NON-NLS-1$
        transfer.setAmount(Values.Amount.factorize(42));
        transfer.insert();

        portfolios.importClient(workspace.id(), client);

        TransactionService xml = new TransactionService(client);
        UUID dbSecurityId = database.select(SECURITIES.ID).from(SECURITIES)
                        .where(SECURITIES.WORKSPACE_ID.eq(workspace.id()))
                        .and(SECURITIES.PP_EXTERNAL_ID.eq(security.getUUID())).fetchSingle(SECURITIES.ID);

        var dbAll = transactions.transactions(workspace.id(), null, null, null, null, null, null, 0, 200);
        var xmlAll = xml.getTransactions(null, null, null, null, null, null, 0, 200);
        assertThat(dbAll.totalElements()).isEqualTo(xmlAll.totalElements());
        assertThat(dbAll.totals().amounts()).containsExactlyInAnyOrderElementsOf(xmlAll.totals().amounts());
        assertThat(dbAll.totals().fees()).containsExactlyInAnyOrderElementsOf(xmlAll.totals().fees());
        assertThat(dbAll.totals().taxes()).containsExactlyInAnyOrderElementsOf(xmlAll.totals().taxes());

        var dbTransfers = transactions.transactions(workspace.id(), null, null, "TRANSFER", null, null, null, 0, 200); //$NON-NLS-1$
        assertThat(dbTransfers.totalElements())
                        .isEqualTo(xml.getTransactions(null, null, "TRANSFER", null, null, null, 0, 200) //$NON-NLS-1$
                                        .totalElements());
        assertThat(dbTransfers.totalElements()).isEqualTo(1);

        var dbSecurity = transactions.transactions(workspace.id(), null, null, null, dbSecurityId.toString(), null, null,
                        0, 200);
        var xmlSecurity = xml.getTransactions(null, null, null, security.getUUID(), null, null, 0, 200);
        assertThat(dbSecurity.totalElements()).isEqualTo(xmlSecurity.totalElements());
        assertThat(dbSecurity.totals().shares()).isEqualByComparingTo(xmlSecurity.totals().shares());

        var from = LocalDate.of(2026, 8, 2);
        var to = LocalDate.of(2026, 8, 4);
        assertThat(transactions.transactions(workspace.id(), from, to, null, null, null, null, 0, 200).totalElements())
                        .isEqualTo(xml.getTransactions(from, to, null, null, null, null, 0, 200).totalElements());
    }

    private Fixture fixture()
    {
        UUID userId = user();
        authenticate(userId);
        Workspace workspace = workspaces.createDatabase(userId, "CSV delta", "EUR"); //$NON-NLS-1$ //$NON-NLS-2$
        Client client = new Client();
        client.setBaseCurrency("EUR"); //$NON-NLS-1$
        Account account = new Account("Checking"); //$NON-NLS-1$
        account.setCurrencyCode("EUR"); //$NON-NLS-1$
        account.addTransaction(new AccountTransaction(DATE.minusDays(1).atStartOfDay(), "EUR", //$NON-NLS-1$
                        Values.Amount.factorize(1_000), null, AccountTransaction.Type.DEPOSIT));
        client.addAccount(account);
        Account other = new Account("Savings"); //$NON-NLS-1$
        other.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addAccount(other);

        Security security = new Security("Existing Security", "US0378331005", "EXIST.DE", null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        security.setCurrencyCode("EUR"); //$NON-NLS-1$
        security.addPrice(new SecurityPrice(DATE, Values.Quote.factorize(100)));
        security.setLatest(new LatestSecurityPrice(DATE, Values.Quote.factorize(100)));
        client.addSecurity(security);
        Portfolio portfolio = new Portfolio("Broker"); //$NON-NLS-1$
        portfolio.setReferenceAccount(account);
        portfolio.addTransaction(new PortfolioTransaction(DATE.atTime(12, 0), "EUR", //$NON-NLS-1$
                        Values.Amount.factorize(1_000), security, Values.Share.factorize(10),
                        PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0));
        client.addPortfolio(portfolio);

        Taxonomy taxonomy = new Taxonomy("Imported taxonomy"); //$NON-NLS-1$
        Classification root = new Classification(null, "csv-root", "Imported taxonomy"); //$NON-NLS-1$ //$NON-NLS-2$
        taxonomy.setRootNode(root);
        Classification equity = new Classification(root, "csv-equity", "Equity"); //$NON-NLS-1$ //$NON-NLS-2$
        root.addChild(equity);
        equity.addAssignment(new Assignment(security));
        client.addTaxonomy(taxonomy);

        portfolios.importClient(workspace.id(), client);
        taxonomies.ensureStandardTaxonomies(workspace.id());
        classifications.ensureEligibility(workspace.id());
        UUID securityId = database.select(SECURITIES.ID).from(SECURITIES)
                        .where(SECURITIES.WORKSPACE_ID.eq(workspace.id()))
                        .and(SECURITIES.PP_EXTERNAL_ID.eq(security.getUUID())).fetchSingle(SECURITIES.ID);
        return new Fixture(workspace.id(), securityId, account.getUUID(), other.getUUID(), portfolio.getUUID(),
                        security.getUUID());
    }

    private void markClassificationState(UUID workspaceId, UUID securityId)
    {
        database.update(CLASSIFICATION_ASSIGNMENTS).set(CLASSIFICATION_ASSIGNMENTS.SOURCE_TYPE, "AUTO") //$NON-NLS-1$
                        .set(CLASSIFICATION_ASSIGNMENTS.PROVIDER, "TEST") //$NON-NLS-1$
                        .set(CLASSIFICATION_ASSIGNMENTS.PROVIDER_KEY, "key") //$NON-NLS-1$
                        .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId))
                        .and(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.eq(securityId)).execute();
        var states = database.selectFrom(SECURITY_CLASSIFICATION_STATES)
                        .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(securityId))
                        .orderBy(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID).fetch();
        database.update(SECURITY_CLASSIFICATION_STATES)
                        .set(SECURITY_CLASSIFICATION_STATES.MANAGEMENT_MODE, "MANUAL") //$NON-NLS-1$
                        .set(SECURITY_CLASSIFICATION_STATES.STATUS, "CURRENT") //$NON-NLS-1$
                        .set(SECURITY_CLASSIFICATION_STATES.MESSAGE, "Manual override") //$NON-NLS-1$
                        .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(securityId))
                        .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(states.getFirst().getTaxonomyId())).execute();
    }

    private Identities identities(UUID workspaceId)
    {
        return new Identities(ids(ACCOUNTS.ID, ACCOUNTS.WORKSPACE_ID, workspaceId),
                        ids(INVESTMENT_PORTFOLIOS.ID, INVESTMENT_PORTFOLIOS.WORKSPACE_ID, workspaceId),
                        ids(SECURITIES.ID, SECURITIES.WORKSPACE_ID, workspaceId),
                        ids(ECONOMIC_EVENTS.ID, ECONOMIC_EVENTS.WORKSPACE_ID, workspaceId),
                        ids(TRANSACTION_LEGS.ID, TRANSACTION_LEGS.WORKSPACE_ID, workspaceId),
                        ids(TAXONOMIES.ID, TAXONOMIES.WORKSPACE_ID, workspaceId),
                        ids(CLASSIFICATIONS.ID, CLASSIFICATIONS.WORKSPACE_ID, workspaceId));
    }

    private List<UUID> ids(org.jooq.TableField<?, UUID> id, org.jooq.TableField<?, UUID> workspace,
                    UUID workspaceId)
    {
        return database.select(id).from(id.getTable()).where(workspace.eq(workspaceId)).orderBy(id).fetch(id);
    }

    private static void assertExistingIdsUnchanged(Identities before, Identities after)
    {
        assertThat(after.accounts()).containsAll(before.accounts());
        assertThat(after.portfolios()).containsAll(before.portfolios());
        assertThat(after.securities()).containsAll(before.securities());
        assertThat(after.events()).containsAll(before.events());
        assertThat(after.legs()).containsAll(before.legs());
        assertThat(after.taxonomies()).containsExactlyElementsOf(before.taxonomies());
        assertThat(after.classifications()).containsExactlyElementsOf(before.classifications());
    }

    private ClassificationRows classificationRows(UUID workspaceId, UUID securityId)
    {
        return new ClassificationRows(database.selectFrom(CLASSIFICATION_ASSIGNMENTS)
                        .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId))
                        .and(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.eq(securityId))
                        .orderBy(CLASSIFICATION_ASSIGNMENTS.ID).fetch().intoMaps(),
                        database.selectFrom(SECURITY_CLASSIFICATION_STATES)
                                        .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId))
                                        .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(securityId))
                                        .orderBy(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID).fetch().intoMaps());
    }

    private List<Map<String, Object>> priceRows(UUID securityId)
    {
        return database.selectFrom(SECURITY_PRICES).where(SECURITY_PRICES.SECURITY_ID.eq(securityId))
                        .orderBy(SECURITY_PRICES.ID).fetch().intoMaps();
    }

    private List<String> eventLegs(UUID workspaceId, String eventType)
    {
        return database.select(TRANSACTION_LEGS.PP_EXTERNAL_ID).from(TRANSACTION_LEGS).join(ECONOMIC_EVENTS)
                        .on(ECONOMIC_EVENTS.ID.eq(TRANSACTION_LEGS.EVENT_ID))
                        .where(ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId))
                        .and(ECONOMIC_EVENTS.EVENT_TYPE.eq(eventType)).orderBy(TRANSACTION_LEGS.RANK)
                        .fetch(TRANSACTION_LEGS.PP_EXTERNAL_ID);
    }

    private long dataVersion(UUID workspaceId)
    {
        return database.select(WORKSPACES.DATA_VERSION).from(WORKSPACES).where(WORKSPACES.ID.eq(workspaceId))
                        .fetchSingle(WORKSPACES.DATA_VERSION);
    }

    private static void addDeposit(Client client, String accountId, double amount)
    {
        account(client, accountId).addTransaction(new AccountTransaction(DATE.plusDays(6).atStartOfDay(), "EUR", //$NON-NLS-1$
                        Values.Amount.factorize(amount), null, AccountTransaction.Type.DEPOSIT));
    }

    private UUID user()
    {
        UUID id = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        database.insertInto(USERS).set(USERS.ID, id).set(USERS.OIDC_ISSUER, "https://id.test") //$NON-NLS-1$
                        .set(USERS.OIDC_SUBJECT, id.toString()).set(USERS.DISPLAY_NAME, "Test") //$NON-NLS-1$
                        .set(USERS.LAST_LOGIN_AT, now).set(USERS.CREATED_AT, now).set(USERS.UPDATED_AT, now).execute();
        return id;
    }

    private static void authenticate(UUID userId)
    {
        Instant now = Instant.now();
        OidcIdToken token = new OidcIdToken("test-token", now, now.plusSeconds(300), //$NON-NLS-1$
                        Map.of("sub", userId.toString(), "iss", "https://id.test")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        var oidcUser = new DefaultOidcUser(List.of(), token);
        var localUser = new UserAccount(userId, "https://id.test", userId.toString(), null, "Test", //$NON-NLS-1$ //$NON-NLS-2$
                        OffsetDateTime.now(ZoneOffset.UTC), 0);
        SecurityContextHolder.getContext()
                        .setAuthentication(new TestingAuthenticationToken(new PortfolioOidcPrincipal(localUser, oidcUser), null));
    }

    private static Account account(Client client, String id)
    {
        return client.getAccounts().stream().filter(value -> value.getUUID().equals(id)).findFirst().orElseThrow();
    }

    private static Portfolio portfolio(Client client, String id)
    {
        return client.getPortfolios().stream().filter(value -> value.getUUID().equals(id)).findFirst().orElseThrow();
    }

    private static Security security(Client client, String id)
    {
        return client.getSecurities().stream().filter(value -> value.getUUID().equals(id)).findFirst().orElseThrow();
    }

    private static List<String> allTransactionIds(Client client)
    {
        return java.util.stream.Stream.concat(
                        client.getAccounts().stream().flatMap(account -> account.getTransactions().stream()),
                        client.getPortfolios().stream().flatMap(portfolio -> portfolio.getTransactions().stream()))
                        .map(Transaction::getUUID).toList();
    }

    private record Fixture(UUID workspaceId, UUID securityId, String accountExternalId,
                    String otherAccountExternalId, String portfolioExternalId, String securityExternalId) {}

    private record Identities(List<UUID> accounts, List<UUID> portfolios, List<UUID> securities,
                    List<UUID> events, List<UUID> legs, List<UUID> taxonomies, List<UUID> classifications) {}

    private record ClassificationRows(List<Map<String, Object>> assignments, List<Map<String, Object>> states) {}
}
