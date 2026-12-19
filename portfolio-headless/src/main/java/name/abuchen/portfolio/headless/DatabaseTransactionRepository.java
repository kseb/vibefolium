package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Accounts.ACCOUNTS;
import static name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;
import static name.abuchen.portfolio.headless.db.tables.InvestmentPortfolios.INVESTMENT_PORTFOLIOS;
import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;
import static name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;
import static name.abuchen.portfolio.headless.db.tables.TransactionUnits.TRANSACTION_UNITS;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Result;
import org.jooq.SortField;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

import name.abuchen.portfolio.headless.ApiDtos.MoneyValue;
import name.abuchen.portfolio.headless.ApiDtos.PriceValue;
import name.abuchen.portfolio.headless.ApiDtos.TransactionEvent;
import name.abuchen.portfolio.headless.ApiDtos.TransactionOwnerInfo;
import name.abuchen.portfolio.headless.ApiDtos.TransactionPage;
import name.abuchen.portfolio.headless.ApiDtos.TransactionTotals;
import name.abuchen.portfolio.headless.ApiDtos.TransactionType;
import name.abuchen.portfolio.headless.db.tables.records.EconomicEventsRecord;
import name.abuchen.portfolio.headless.db.tables.records.TransactionLegsRecord;
import name.abuchen.portfolio.headless.db.tables.records.TransactionUnitsRecord;
import name.abuchen.portfolio.money.Values;

@Repository
class DatabaseTransactionRepository
{
    private static final int MAX_PAGE_SIZE = 200;
    private final DSLContext database;

    DatabaseTransactionRepository(DSLContext database)
    {
        this.database = database;
    }

    TransactionPage transactions(UUID workspaceId, LocalDate from, LocalDate to, String requestedType,
                    String securityId, String accountId, String portfolioId, int page, int size)
    {
        return transactions(workspaceId, from, to, requestedType, securityId, accountId, portfolioId, page, size,
                        false, TransactionSort.DATE, TransactionSort.Direction.DESC);
    }

    TransactionPage transactions(UUID workspaceId, LocalDate from, LocalDate to, String requestedType,
                    String securityId, String accountId, String portfolioId, int page, int size, boolean incomeOnly,
                    TransactionSort sort, TransactionSort.Direction direction)
    {
        securityId = entityId(workspaceId, "SECURITY", securityId);
        accountId = entityId(workspaceId, "ACCOUNT", accountId);
        portfolioId = entityId(workspaceId, "PORTFOLIO", portfolioId);
        validate(workspaceId, from, to, requestedType, securityId, accountId, portfolioId, page, size);
        TransactionType type = parseType(requestedType);
        List<String> eventTypes = eventTypeCodes(type);
        if (incomeOnly)
        {
            var incomeTypes = List.of("DIVIDEND", "INTEREST", "INTEREST_CHARGE");
            eventTypes = type == null ? incomeTypes : eventTypes.stream().filter(incomeTypes::contains).toList();
            if (eventTypes.isEmpty()) return new TransactionPage(List.of(), page, size, 0, 0,
                            new TransactionTotals(null, List.of(), List.of(), List.of()));
        }
        UUID securityUuid = securityId == null ? null : UUID.fromString(securityId);
        UUID accountUuid = accountId == null ? null : UUID.fromString(accountId);
        UUID portfolioUuid = portfolioId == null ? null : UUID.fromString(portfolioId);

        Condition condition = eventCondition(workspaceId, from, to, eventTypes, accountUuid, portfolioUuid, securityUuid);

        long totalElements = database.fetchCount(ECONOMIC_EVENTS, condition);
        int totalPages = totalElements == 0 ? 0 : (int) ((totalElements + size - 1) / size);

        List<TransactionEvent> pageItems = List.of();
        long offset = (long) page * size;
        if (totalElements > 0 && offset < totalElements)
        {
            Result<EconomicEventsRecord> events = database.selectFrom(ECONOMIC_EVENTS).where(condition)
                            .orderBy(sortOrder(sort, direction)).limit(size)
                            .offset((int) offset).fetch();
            pageItems = mapEvents(events);
        }

        TransactionTotals totals = totals(workspaceId, from, to, eventTypes, accountUuid, portfolioUuid, securityUuid,
                        securityId != null, totalElements == 0);

        return new TransactionPage(pageItems, page, size, totalElements, totalPages, totals);
    }

    private static List<SortField<?>> sortOrder(TransactionSort sort, TransactionSort.Direction direction)
    {
        var type = DSL.when(ECONOMIC_EVENTS.EVENT_TYPE.in("ACCOUNT_TRANSFER", "PORTFOLIO_TRANSFER"), "TRANSFER")
                        .otherwise(ECONOMIC_EVENTS.EVENT_TYPE);
        Field<?> value = switch (sort)
        {
            case DATE -> ECONOMIC_EVENTS.EVENT_TIME;
            case IMPORTED -> ECONOMIC_EVENTS.IMPORTED_AT;
            case TYPE -> type;
            case DESCRIPTION -> DSL.field(DSL.select(DSL.lower(DSL.coalesce(SECURITIES.NAME, TRANSACTION_LEGS.NOTE, type)))
                            .from(TRANSACTION_LEGS).leftJoin(SECURITIES).on(SECURITIES.ID.eq(TRANSACTION_LEGS.SECURITY_ID))
                            .where(TRANSACTION_LEGS.EVENT_ID.eq(ECONOMIC_EVENTS.ID)).and(representativeLeg())
                            .orderBy(TRANSACTION_LEGS.RANK).limit(1));
            case SHARES -> representativeValue(DSL.nullif(TRANSACTION_LEGS.SHARES_SCALED, 0L));
            case AMOUNT -> representativeValue(TRANSACTION_LEGS.AMOUNT_MINOR);
        };
        var ordered = (direction == TransactionSort.Direction.ASC ? value.asc() : value.desc()).nullsLast();
        return switch (sort)
        {
            case DATE -> List.of(ordered, ECONOMIC_EVENTS.ID.asc());
            case AMOUNT -> List.of(representativeValue(TRANSACTION_LEGS.CURRENCY_CODE).asc(), ordered,
                            ECONOMIC_EVENTS.EVENT_TIME.desc(), ECONOMIC_EVENTS.ID.asc());
            default -> List.of(ordered, ECONOMIC_EVENTS.EVENT_TIME.desc(), ECONOMIC_EVENTS.ID.asc());
        };
    }

    private static <T> Field<T> representativeValue(Field<T> value)
    {
        return DSL.field(DSL.select(value).from(TRANSACTION_LEGS)
                        .where(TRANSACTION_LEGS.EVENT_ID.eq(ECONOMIC_EVENTS.ID)).and(representativeLeg())
                        .orderBy(TRANSACTION_LEGS.RANK).limit(1));
    }

    private static Condition representativeLeg()
    {
        var trade = ECONOMIC_EVENTS.EVENT_TYPE.in("BUY", "SELL");
        return trade.and(TRANSACTION_LEGS.LEG_KIND.eq("PORTFOLIO"))
                        .or(trade.not().and(TRANSACTION_LEGS.RANK.eq(0)));
    }

    private String entityId(UUID workspace, String kind, String id)
    {
        if (id == null) return null;
        UUID resolved = switch (kind) {
            case "ACCOUNT" -> database.select(ACCOUNTS.ID).from(ACCOUNTS).where(ACCOUNTS.WORKSPACE_ID.eq(workspace))
                            .and(ACCOUNTS.PP_EXTERNAL_ID.eq(id).or(ACCOUNTS.ID.cast(String.class).eq(id))).fetchOne(ACCOUNTS.ID);
            case "PORTFOLIO" -> database.select(INVESTMENT_PORTFOLIOS.ID).from(INVESTMENT_PORTFOLIOS).where(INVESTMENT_PORTFOLIOS.WORKSPACE_ID.eq(workspace))
                            .and(INVESTMENT_PORTFOLIOS.PP_EXTERNAL_ID.eq(id).or(INVESTMENT_PORTFOLIOS.ID.cast(String.class).eq(id))).fetchOne(INVESTMENT_PORTFOLIOS.ID);
            default -> database.select(SECURITIES.ID).from(SECURITIES).where(SECURITIES.WORKSPACE_ID.eq(workspace))
                            .and(SECURITIES.PP_EXTERNAL_ID.eq(id).or(SECURITIES.ID.cast(String.class).eq(id))).fetchOne(SECURITIES.ID);
        };
        if (resolved == null) throw new ResourceNotFoundException("Filter record not found");
        return resolved.toString();
    }

    /**
     * Loads the referenced legs, units, and owner/security names for the given
     * page of events in a constant number of queries, then maps each event to a
     * DTO without any further database access.
     */
    private List<TransactionEvent> mapEvents(Result<EconomicEventsRecord> events)
    {
        if (events.isEmpty())
            return List.of();

        List<UUID> eventIds = events.stream().map(EconomicEventsRecord::getId).toList();
        Map<UUID, Result<TransactionLegsRecord>> legsByEvent = database.selectFrom(TRANSACTION_LEGS)
                        .where(TRANSACTION_LEGS.EVENT_ID.in(eventIds)).orderBy(TRANSACTION_LEGS.EVENT_ID,
                                        TRANSACTION_LEGS.RANK)
                        .fetchGroups(TRANSACTION_LEGS.EVENT_ID);

        Set<UUID> legIds = new HashSet<>();
        Set<UUID> securityIds = new HashSet<>();
        Set<UUID> accountIds = new HashSet<>();
        Set<UUID> portfolioIds = new HashSet<>();
        for (Result<TransactionLegsRecord> group : legsByEvent.values())
        {
            for (TransactionLegsRecord leg : group)
            {
                legIds.add(leg.getId());
                if (leg.getSecurityId() != null)
                    securityIds.add(leg.getSecurityId());
                if (leg.getAccountId() != null)
                    accountIds.add(leg.getAccountId());
                if (leg.getInvestmentPortfolioId() != null)
                    portfolioIds.add(leg.getInvestmentPortfolioId());
            }
        }

        Map<UUID, Result<TransactionUnitsRecord>> unitsByLeg = legIds.isEmpty() ? Map.of()
                        : database.selectFrom(TRANSACTION_UNITS).where(TRANSACTION_UNITS.TRANSACTION_LEG_ID.in(legIds))
                                        .orderBy(TRANSACTION_UNITS.TRANSACTION_LEG_ID, TRANSACTION_UNITS.RANK)
                                        .fetchGroups(TRANSACTION_UNITS.TRANSACTION_LEG_ID);
        Map<UUID, String> securityNames = names(SECURITIES.ID, SECURITIES.NAME, securityIds);
        Map<UUID, String> accountNames = names(ACCOUNTS.ID, ACCOUNTS.NAME, accountIds);
        Map<UUID, String> portfolioNames = names(INVESTMENT_PORTFOLIOS.ID, INVESTMENT_PORTFOLIOS.NAME, portfolioIds);

        return events.stream().map(event -> mapEvent(event, legsByEvent, unitsByLeg, securityNames, accountNames,
                        portfolioNames)).toList();
    }

    private <R extends org.jooq.Record> Map<UUID, String> names(org.jooq.TableField<R, UUID> idField,
                    org.jooq.TableField<R, String> nameField, Set<UUID> ids)
    {
        if (ids.isEmpty())
            return Map.of();
        return database.select(idField, nameField).from(idField.getTable()).where(idField.in(ids)).fetchMap(idField,
                        nameField);
    }

    private TransactionEvent mapEvent(EconomicEventsRecord event, Map<UUID, Result<TransactionLegsRecord>> legsByEvent,
                    Map<UUID, Result<TransactionUnitsRecord>> unitsByLeg, Map<UUID, String> securityNames,
                    Map<UUID, String> accountNames, Map<UUID, String> portfolioNames)
    {
        String eventType = event.getEventType();
        Result<TransactionLegsRecord> legGroup = legsByEvent.get(event.getId());
        List<TransactionLegsRecord> legs = legGroup == null ? List.of() : legGroup;
        TransactionLegsRecord representative = switch (eventType)
        {
            case "BUY", "SELL" -> legs.stream().filter(leg -> "PORTFOLIO".equals(leg.getLegKind())).findFirst() //$NON-NLS-1$ //$NON-NLS-2$
                            .orElseThrow();
            default -> legs.getFirst();
        };
        TransactionLegsRecord accountLeg = legs.stream().filter(leg -> "ACCOUNT".equals(leg.getLegKind())).findFirst() //$NON-NLS-1$
                        .orElse(null);
        TransactionLegsRecord portfolioLeg = legs.stream().filter(leg -> "PORTFOLIO".equals(leg.getLegKind())) //$NON-NLS-1$
                        .findFirst().orElse(null);
        Result<TransactionUnitsRecord> unitGroup = unitsByLeg.get(representative.getId());
        List<TransactionUnitsRecord> units = unitGroup == null ? List.of() : unitGroup;
        String securityName = representative.getSecurityId() == null ? null : securityNames.get(representative.getSecurityId());
        String accountName = accountLeg == null ? null : accountNames.get(accountLeg.getAccountId());
        String portfolioName = portfolioLeg == null ? null : portfolioNames.get(portfolioLeg.getInvestmentPortfolioId());
        long fees = units.stream().filter(unit -> "FEE".equals(unit.getUnitType())) //$NON-NLS-1$
                        .mapToLong(TransactionUnitsRecord::getAmountMinor).sum();
        long taxes = units.stream().filter(unit -> "TAX".equals(unit.getUnitType())) //$NON-NLS-1$
                        .mapToLong(TransactionUnitsRecord::getAmountMinor).sum();
        long gross = representative.getAmountMinor();
        if ("BUY".equals(eventType)) //$NON-NLS-1$
            gross -= fees + taxes;
        else if ("SELL".equals(eventType) || "DIVIDEND".equals(eventType)) //$NON-NLS-1$ //$NON-NLS-2$
            gross += fees + taxes;
        BigDecimal shares = representative.getSharesScaled() == 0 ? null
                        : BigDecimal.valueOf(representative.getSharesScaled(), Values.Share.precision());
        PriceValue price = shares == null || !("BUY".equals(eventType) || "SELL".equals(eventType)) ? null //$NON-NLS-1$ //$NON-NLS-2$
                        : new PriceValue(BigDecimal.valueOf(gross)
                                        .movePointRight(Values.Quote.precisionDeltaToMoney())
                                        .movePointRight(Values.Share.precision())
                                        .divide(BigDecimal.valueOf(representative.getSharesScaled()), 0, RoundingMode.HALF_EVEN)
                                        .movePointLeft(Values.Quote.precision()), representative.getCurrencyCode());

        TransactionOwnerInfo sourceAccount = null, destinationAccount = null, sourcePortfolio = null,
                        destinationPortfolio = null;
        MoneyValue sourceAmount = null, destinationAmount = null;
        if ("ACCOUNT_TRANSFER".equals(eventType)) //$NON-NLS-1$
        {
            TransactionLegsRecord source = legs.stream().filter(leg -> "SOURCE".equals(leg.getLegRole())).findFirst() //$NON-NLS-1$
                            .orElseThrow();
            TransactionLegsRecord destination = legs.stream().filter(leg -> "DESTINATION".equals(leg.getLegRole())) //$NON-NLS-1$
                            .findFirst().orElseThrow();
            sourceAccount = new TransactionOwnerInfo(source.getAccountId().toString(),
                            accountNames.get(source.getAccountId()));
            destinationAccount = new TransactionOwnerInfo(destination.getAccountId().toString(),
                            accountNames.get(destination.getAccountId()));
            sourceAmount = money(source.getAmountMinor(), source.getCurrencyCode());
            destinationAmount = money(destination.getAmountMinor(), destination.getCurrencyCode());
            accountLeg = source;
            accountName = sourceAccount.name();
        }
        else if ("PORTFOLIO_TRANSFER".equals(eventType)) //$NON-NLS-1$
        {
            TransactionLegsRecord source = legs.stream().filter(leg -> "SOURCE".equals(leg.getLegRole())).findFirst() //$NON-NLS-1$
                            .orElseThrow();
            TransactionLegsRecord destination = legs.stream().filter(leg -> "DESTINATION".equals(leg.getLegRole())) //$NON-NLS-1$
                            .findFirst().orElseThrow();
            sourcePortfolio = new TransactionOwnerInfo(source.getInvestmentPortfolioId().toString(),
                            portfolioNames.get(source.getInvestmentPortfolioId()));
            destinationPortfolio = new TransactionOwnerInfo(destination.getInvestmentPortfolioId().toString(),
                            portfolioNames.get(destination.getInvestmentPortfolioId()));
            portfolioLeg = source;
            portfolioName = sourcePortfolio.name();
        }

        return new TransactionEvent(event.getId().toString(), representative.getTransactionTime(), apiType(eventType),
                        string(representative.getSecurityId()), securityName,
                        accountLeg == null ? null : string(accountLeg.getAccountId()), accountName,
                        portfolioLeg == null ? null : string(portfolioLeg.getInvestmentPortfolioId()), portfolioName,
                        sourceAccount, destinationAccount, sourcePortfolio, destinationPortfolio, shares, price,
                        money(representative.getAmountMinor(), representative.getCurrencyCode()),
                        isGrossType(eventType) ? money(gross, representative.getCurrencyCode()) : null,
                        fees == 0 ? null : money(fees, representative.getCurrencyCode()),
                        taxes == 0 ? null : money(taxes, representative.getCurrencyCode()), sourceAmount,
                        destinationAmount, representative.getCurrencyCode(), representative.getNote(),
                        event.getImportedAt() == null ? null : event.getImportedAt().toInstant());
    }

    /**
     * Aggregates the page-independent totals over the same matching event set as
     * the page query, using the representative leg of each event. A leg is
     * representative for BUY/SELL when it is the PORTFOLIO leg, and for every
     * other event type when it has rank zero (the first leg). This mirrors the
     * selection in {@link #mapEvent}.
     */
    private TransactionTotals totals(UUID workspaceId, LocalDate from, LocalDate to, List<String> eventTypes,
                    UUID accountId, UUID portfolioId, UUID securityId, boolean includeShares, boolean empty)
    {
        if (empty)
            return new TransactionTotals(includeShares ? BigDecimal.ZERO : null, List.of(), List.of(), List.of());

        Condition base = ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId);
        if (from != null)
            base = base.and(ECONOMIC_EVENTS.EVENT_TIME.ge(from.atStartOfDay()));
        if (to != null)
            base = base.and(ECONOMIC_EVENTS.EVENT_TIME.lt(to.plusDays(1).atStartOfDay()));
        if (eventTypes != null)
            base = base.and(ECONOMIC_EVENTS.EVENT_TYPE.in(eventTypes));
        base = base.and(ownerCondition(accountId, portfolioId, securityId));

        Condition representative = representativeLeg();

        var amountField = DSL.sum(TRANSACTION_LEGS.AMOUNT_MINOR).as("amount_sum"); //$NON-NLS-1$
        var sharesField = DSL.sum(TRANSACTION_LEGS.SHARES_SCALED).as("shares_sum"); //$NON-NLS-1$
        var amountRows = database.select(TRANSACTION_LEGS.CURRENCY_CODE, amountField, sharesField).from(TRANSACTION_LEGS)
                        .join(ECONOMIC_EVENTS).on(ECONOMIC_EVENTS.ID.eq(TRANSACTION_LEGS.EVENT_ID)).where(base)
                        .and(representative).groupBy(TRANSACTION_LEGS.CURRENCY_CODE)
                        .orderBy(TRANSACTION_LEGS.CURRENCY_CODE).fetch();

        var amounts = new TreeMap<String, BigDecimal>();
        BigDecimal shares = includeShares ? BigDecimal.ZERO : null;
        for (var row : amountRows)
        {
            String currency = row.get(TRANSACTION_LEGS.CURRENCY_CODE);
            BigDecimal amount = row.get(amountField);
            if (amount != null)
                amounts.merge(currency, amount.movePointLeft(Values.Money.precision()), BigDecimal::add);
            if (includeShares && row.get(sharesField) != null)
                shares = shares.add(row.get(sharesField).movePointLeft(Values.Share.precision()));
        }

        var feeField = DSL.sum(TRANSACTION_UNITS.AMOUNT_MINOR).as("unit_sum"); //$NON-NLS-1$
        var unitRows = database.select(TRANSACTION_UNITS.UNIT_TYPE, TRANSACTION_UNITS.AMOUNT_CURRENCY_CODE, feeField)
                        .from(TRANSACTION_UNITS).join(TRANSACTION_LEGS)
                        .on(TRANSACTION_LEGS.ID.eq(TRANSACTION_UNITS.TRANSACTION_LEG_ID)).join(ECONOMIC_EVENTS)
                        .on(ECONOMIC_EVENTS.ID.eq(TRANSACTION_LEGS.EVENT_ID)).where(base).and(representative)
                        .and(TRANSACTION_UNITS.UNIT_TYPE.in("FEE", "TAX")) //$NON-NLS-1$ //$NON-NLS-2$
                        .groupBy(TRANSACTION_UNITS.UNIT_TYPE, TRANSACTION_UNITS.AMOUNT_CURRENCY_CODE)
                        .orderBy(TRANSACTION_UNITS.UNIT_TYPE, TRANSACTION_UNITS.AMOUNT_CURRENCY_CODE).fetch();
        var fees = new TreeMap<String, BigDecimal>();
        var taxes = new TreeMap<String, BigDecimal>();
        for (var row : unitRows)
        {
            BigDecimal total = row.get(feeField);
            if (total == null || total.signum() == 0)
                continue;
            var target = "FEE".equals(row.get(TRANSACTION_UNITS.UNIT_TYPE)) ? fees : taxes; //$NON-NLS-1$
            target.merge(row.get(TRANSACTION_UNITS.AMOUNT_CURRENCY_CODE),
                            total.movePointLeft(Values.Money.precision()), BigDecimal::add);
        }

        return new TransactionTotals(shares, moneyValues(amounts), moneyValues(fees), moneyValues(taxes));
    }

    private static List<MoneyValue> moneyValues(Map<String, BigDecimal> sums)
    {
        List<MoneyValue> answer = new ArrayList<>(sums.size());
        sums.forEach((currency, amount) -> answer.add(new MoneyValue(amount, currency)));
        return List.copyOf(answer);
    }

    private static Condition eventCondition(UUID workspaceId, LocalDate from, LocalDate to, List<String> eventTypes,
                    UUID accountId, UUID portfolioId, UUID securityId)
    {
        Condition condition = ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId);
        if (from != null)
            condition = condition.and(ECONOMIC_EVENTS.EVENT_TIME.ge(from.atStartOfDay()));
        if (to != null)
            condition = condition.and(ECONOMIC_EVENTS.EVENT_TIME.lt(to.plusDays(1).atStartOfDay()));
        if (eventTypes != null)
            condition = condition.and(ECONOMIC_EVENTS.EVENT_TYPE.in(eventTypes));
        return condition.and(ownerCondition(accountId, portfolioId, securityId));
    }

    /**
     * Matches the owner filters that were previously applied in Java. Only the
     * representative leg carries a security, and account/portfolio legs are the
     * only legs that carry their respective owner, so an EXISTS on any leg is
     * equivalent to the DTO-level match.
     */
    private static Condition ownerCondition(UUID accountId, UUID portfolioId, UUID securityId)
    {
        var leg = TRANSACTION_LEGS.as("filter_leg"); //$NON-NLS-1$
        Condition condition = DSL.noCondition();
        if (accountId != null)
            condition = condition.and(DSL.exists(DSL.selectOne().from(leg).where(leg.EVENT_ID.eq(ECONOMIC_EVENTS.ID))
                            .and(leg.ACCOUNT_ID.eq(accountId))));
        if (portfolioId != null)
            condition = condition.and(DSL.exists(DSL.selectOne().from(leg).where(leg.EVENT_ID.eq(ECONOMIC_EVENTS.ID))
                            .and(leg.INVESTMENT_PORTFOLIO_ID.eq(portfolioId))));
        if (securityId != null)
            condition = condition.and(DSL.exists(DSL.selectOne().from(leg).where(leg.EVENT_ID.eq(ECONOMIC_EVENTS.ID))
                            .and(leg.SECURITY_ID.eq(securityId))));
        return condition;
    }

    private static List<String> eventTypeCodes(TransactionType type)
    {
        if (type == null)
            return null;
        if (type == TransactionType.TRANSFER)
            return List.of("ACCOUNT_TRANSFER", "PORTFOLIO_TRANSFER"); //$NON-NLS-1$ //$NON-NLS-2$
        return List.of(type.name());
    }

    private void validate(UUID workspaceId, LocalDate from, LocalDate to, String type, String securityId,
                    String accountId, String portfolioId, int page, int size)
    {
        if (from != null && to != null && from.isAfter(to))
            throw new IllegalArgumentException("Query parameter 'from' must not be after 'to'"); //$NON-NLS-1$
        parseType(type);
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE)
            throw new IllegalArgumentException("Invalid transaction page or size"); //$NON-NLS-1$
        validateEntity(workspaceId, securityId, SECURITIES.ID, SECURITIES.WORKSPACE_ID, "Security"); //$NON-NLS-1$
        validateEntity(workspaceId, accountId, ACCOUNTS.ID, ACCOUNTS.WORKSPACE_ID, "Account"); //$NON-NLS-1$
        validateEntity(workspaceId, portfolioId, INVESTMENT_PORTFOLIOS.ID, INVESTMENT_PORTFOLIOS.WORKSPACE_ID,
                        "Portfolio"); //$NON-NLS-1$
    }

    private <R extends org.jooq.Record> void validateEntity(UUID workspaceId, String id,
                    org.jooq.TableField<R, UUID> idField, org.jooq.TableField<R, UUID> workspaceField, String label)
    {
        if (id == null)
            return;
        UUID parsed;
        try { parsed = UUID.fromString(id); }
        catch (IllegalArgumentException e) { throw new ResourceNotFoundException(label + " not found: " + id); } //$NON-NLS-1$
        if (!database.fetchExists(idField.getTable(), idField.eq(parsed).and(workspaceField.eq(workspaceId))))
            throw new ResourceNotFoundException(label + " not found: " + id); //$NON-NLS-1$
    }

    private static TransactionType parseType(String type)
    {
        if (type == null || type.isBlank()) return null;
        try { return TransactionType.valueOf(type.toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("Unknown transaction type: " + type); } //$NON-NLS-1$
    }

    private static TransactionType apiType(String type)
    {
        return switch (type)
        {
            case "ACCOUNT_TRANSFER", "PORTFOLIO_TRANSFER" -> TransactionType.TRANSFER; //$NON-NLS-1$ //$NON-NLS-2$
            default -> TransactionType.valueOf(type);
        };
    }

    private static boolean isGrossType(String type) { return "BUY".equals(type) || "SELL".equals(type) || "DIVIDEND".equals(type); } //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    private static MoneyValue money(long amount, String currency) { return new MoneyValue(BigDecimal.valueOf(amount, Values.Money.precision()), currency); }
    private static String string(UUID id) { return id == null ? null : id.toString(); }
}
