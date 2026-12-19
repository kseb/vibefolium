package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Accounts.ACCOUNTS;
import static name.abuchen.portfolio.headless.db.tables.InvestmentPortfolios.INVESTMENT_PORTFOLIOS;
import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;
import static name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;
import static name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;
import static name.abuchen.portfolio.headless.db.tables.TransactionUnits.TRANSACTION_UNITS;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.model.TransactionPair;

@Service
class BookingService
{
    record Leg(String type, String owner, String currency, ApiDtos.MoneyValue amount, java.math.BigDecimal shares) {
    }

    record Preview(long dataVersion, String transactionId, BookingModel.Draft draft, ApiDtos.Overview before,
                    ApiDtos.Overview after, List<String> warnings, List<Leg> legs) {
    }

    record Result(long dataVersion, String transactionId) {
    }

    record EntityRequest(String kind, String name, String currency, String referenceAccountId) {
    }

    record EntityResult(String id) {
    }

    record Options(List<ApiDtos.AccountInfo> accounts, List<ApiDtos.PortfolioInfo> portfolios,
                    List<ApiDtos.SecurityInfo> securities) {
    }

    private final DatabaseCsvWorkspaceAccess access;
    private final WorkspaceRevisionService revisions;
    private final DSLContext database;
    private final ObjectMapper json;

    BookingService(DatabaseCsvWorkspaceAccess access, WorkspaceRevisionService revisions, DSLContext database,
                    ObjectMapper json)
    {
        this.access = access;
        this.revisions = revisions;
        this.database = database;
        this.json = json;
    }

    Options options(UUID workspace)
    {
        var service = new PortfolioService(access.currentClient(workspace.toString()));
        return new Options(service.getAccounts(), service.getPortfolios(), service.getSecurities());
    }

    Preview details(UUID workspace, String id)
    {
        var snapshot = access.snapshot(workspace.toString());
        var pair = resolve(snapshot.client(), workspace, id);
        var overview = new PortfolioService(snapshot.client()).getOverview();
        return new Preview(snapshot.dataVersion(), id, BookingModel.draft(pair), overview, overview, List.of(),
                        List.of());
    }

    Preview preview(UUID workspace, String id, BookingModel.Draft draft)
    {
        var snapshot = access.snapshot(workspace.toString());
        var before = new PortfolioService(snapshot.client()).getOverview();
        var pair = id == null ? null : resolve(snapshot.client(), workspace, id);
        var applied = BookingModel.apply(snapshot.client(), draft, pair);
        return new Preview(snapshot.dataVersion(), id, draft, before,
                        new PortfolioService(snapshot.client()).getOverview(), applied.warnings(),
                        applied.legs().stream().map(p -> new Leg(BookingModel.type(p.getTransaction()),
                                        p.getOwner() instanceof Account a ? a.getName()
                                                        : ((Portfolio) p.getOwner()).getName(),
                                        p.getTransaction().getCurrencyCode(),
                                        PortfolioService.moneyValue(p.getTransaction().getMonetaryAmount()),
                                        java.math.BigDecimal.valueOf(p.getTransaction().getShares(),
                                                        name.abuchen.portfolio.money.Values.Share.precision())))
                                        .toList());
    }

    @Transactional
    Result save(UUID workspace, String id, long expectedVersion, BookingModel.Draft draft)
    {
        access.currentClient(workspace.toString()); // ownership before locking
                                                    // or resolving IDs
        revisions.validateExpected(workspace, expectedVersion);
        var snapshot = access.snapshot(workspace.toString());
        var pair = id == null ? null : resolve(snapshot.client(), workspace, id);
        var oldDraft = pair == null ? null : BookingModel.draft(pair);
        UUID eventId = pair == null ? null : eventFor(workspace, pair.getTransaction().getUUID());
        var applied = BookingModel.apply(snapshot.client(), draft, pair);
        if (pair == null)
        {
            access.commit(workspace.toString(), expectedVersion, snapshot.classificationToken(), snapshot.client());
            eventId = eventFor(workspace, applied.legs().getFirst().getTransaction().getUUID());
        }
        else
        {
            for (var leg : applied.legs())
                persistLeg(workspace, eventId, leg);
            database.update(ECONOMIC_EVENTS).set(ECONOMIC_EVENTS.EVENT_TIME, draft.dateTime())
                            .set(ECONOMIC_EVENTS.VERSION, ECONOMIC_EVENTS.VERSION.plus(1L))
                            .where(ECONOMIC_EVENTS.ID.eq(eventId)).execute();
            revisions.advance(workspace);
        }
        database.insertInto(DSL.table("booking_audit"))
                        .columns(DSL.field("id"), DSL.field("workspace_id"), DSL.field("event_id"),
                                        DSL.field("user_id"), DSL.field("before_json"), DSL.field("after_json"))
                        .values(UUID.randomUUID(), workspace, eventId, WorkspaceService.currentUserId(), json(oldDraft),
                                        json(draft))
                        .execute();
        return new Result(expectedVersion + 1, eventId.toString());
    }

    @Transactional
    EntityResult createEntity(UUID workspace, EntityRequest request)
    {
        var snapshot = access.snapshot(workspace.toString());
        String id = BookingModel.createEntity(snapshot.client(), request);
        access.commit(workspace.toString(), snapshot.dataVersion(), snapshot.classificationToken(), snapshot.client());
        return new EntityResult(id);
    }

    private TransactionPair<?> resolve(Client client, UUID workspace, String id)
    {
        var leg = database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspace))
                        .and(TRANSACTION_LEGS.PP_EXTERNAL_ID.eq(id).or(TRANSACTION_LEGS.EVENT_ID.eq(parse(id))))
                        .orderBy(TRANSACTION_LEGS.RANK).fetchAny();
        if (leg == null)
            throw new ResourceNotFoundException("Transaction not found");
        return BookingModel.allLegs(client).stream()
                        .filter(p -> p.getTransaction().getUUID().equals(leg.getPpExternalId())).findFirst()
                        .orElseThrow(() -> new ResourceNotFoundException("Transaction not found"));
    }

    private static UUID parse(String id)
    {
        try
        {
            return UUID.fromString(id);
        }
        catch (IllegalArgumentException e)
        {
            return null;
        }
    }

    UUID eventFor(UUID workspace, String ppId)
    {
        return database.select(TRANSACTION_LEGS.EVENT_ID).from(TRANSACTION_LEGS)
                        .where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspace))
                        .and(TRANSACTION_LEGS.PP_EXTERNAL_ID.eq(ppId)).fetchSingle(TRANSACTION_LEGS.EVENT_ID);
    }

    private String json(Object value)
    {
        try
        {
            return json.writeValueAsString(value);
        }
        catch (JsonProcessingException e)
        {
            throw new IllegalStateException(e);
        }
    }

    void persistLeg(UUID workspace, UUID event, TransactionPair<?> pair)
    {
        Transaction tx = pair.getTransaction();
        var row = database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspace))
                        .and(TRANSACTION_LEGS.EVENT_ID.eq(event)).and(TRANSACTION_LEGS.PP_EXTERNAL_ID.eq(tx.getUUID()))
                        .fetchSingle();
        boolean account = tx instanceof AccountTransaction;
        UUID owner = account ? database.select(ACCOUNTS.ID).from(ACCOUNTS).where(ACCOUNTS.WORKSPACE_ID.eq(workspace))
                        .and(ACCOUNTS.PP_EXTERNAL_ID.eq(pair.getOwner().getUUID())).fetchSingle(ACCOUNTS.ID)
                        : database.select(INVESTMENT_PORTFOLIOS.ID).from(INVESTMENT_PORTFOLIOS)
                                        .where(INVESTMENT_PORTFOLIOS.WORKSPACE_ID.eq(workspace))
                                        .and(INVESTMENT_PORTFOLIOS.PP_EXTERNAL_ID.eq(pair.getOwner().getUUID()))
                                        .fetchSingle(INVESTMENT_PORTFOLIOS.ID);
        UUID security = tx.getSecurity() == null ? null
                        : database.select(SECURITIES.ID).from(SECURITIES).where(SECURITIES.WORKSPACE_ID.eq(workspace))
                                        .and(SECURITIES.PP_EXTERNAL_ID.eq(tx.getSecurity().getUUID()))
                                        .fetchSingle(SECURITIES.ID);
        database.update(TRANSACTION_LEGS).set(TRANSACTION_LEGS.ACCOUNT_ID, account ? owner : null)
                        .set(TRANSACTION_LEGS.INVESTMENT_PORTFOLIO_ID, account ? null : owner)
                        .set(TRANSACTION_LEGS.TRANSACTION_TIME, tx.getDateTime())
                        .set(TRANSACTION_LEGS.EX_DATE_TIME, account ? ((AccountTransaction) tx).getExDate() : null)
                        .set(TRANSACTION_LEGS.SECURITY_ID, security)
                        .set(TRANSACTION_LEGS.CURRENCY_CODE, tx.getCurrencyCode())
                        .set(TRANSACTION_LEGS.AMOUNT_MINOR, tx.getAmount())
                        .set(TRANSACTION_LEGS.SHARES_SCALED, tx.getShares()).set(TRANSACTION_LEGS.NOTE, tx.getNote())
                        .set(TRANSACTION_LEGS.SOURCE, tx.getSource())
                        .set(TRANSACTION_LEGS.PP_UPDATED_AT, OffsetDateTime.ofInstant(Instant.now(), ZoneOffset.UTC))
                        .set(TRANSACTION_LEGS.VERSION, row.getVersion() + 1).where(TRANSACTION_LEGS.ID.eq(row.getId()))
                        .execute();
        var stored = database.selectFrom(TRANSACTION_UNITS).where(TRANSACTION_UNITS.TRANSACTION_LEG_ID.eq(row.getId()))
                        .orderBy(TRANSACTION_UNITS.RANK).fetch();
        var units = tx.getUnits().toList();
        for (int rank = 0; rank < units.size(); rank++)
        {
            var unit = units.get(rank);
            var record = rank < stored.size() ? stored.get(rank) : database.newRecord(TRANSACTION_UNITS);
            if (rank >= stored.size())
            {
                record.setId(UUID.randomUUID());
                record.setTransactionLegId(row.getId());
                record.setRank(rank);
            }
            record.setUnitType(unit.getType().name());
            record.setAmountCurrencyCode(unit.getAmount().getCurrencyCode());
            record.setAmountMinor(unit.getAmount().getAmount());
            record.setForexCurrencyCode(unit.getForex() == null ? null : unit.getForex().getCurrencyCode());
            record.setForexAmountMinor(unit.getForex() == null ? null : unit.getForex().getAmount());
            record.setExchangeRate(unit.getExchangeRate());
            record.store();
        }
        database.deleteFrom(TRANSACTION_UNITS).where(TRANSACTION_UNITS.TRANSACTION_LEG_ID.eq(row.getId()))
                        .and(TRANSACTION_UNITS.RANK.ge(units.size())).execute();
    }
}
