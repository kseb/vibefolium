package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.ReconciliationModel.*;
import static name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientReconstruction;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.PortfolioTransferEntry;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.TransactionPair;
import name.abuchen.portfolio.money.CurrencyConverterImpl;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.snapshot.PortfolioSnapshot;

@Service
class ReconciliationChanges
{
    record Leg(TransactionPair<?> pair, BookingModel.Draft draft) {}
    record Plan(DatabaseCsvWorkspaceAccess.Snapshot snapshot, Client client, Map<String, Leg> after,
                    List<Change> changes, List<String> consents) {}

    private final DatabaseCsvWorkspaceAccess access;
    private final WorkspaceRevisionService revisions;
    private final BookingService bookings;
    private final TransactionDeletionService deletions;
    private final DSLContext database;
    private final ObjectMapper json;

    ReconciliationChanges(DatabaseCsvWorkspaceAccess access, WorkspaceRevisionService revisions, BookingService bookings,
                    TransactionDeletionService deletions, DSLContext database, ObjectMapper json)
    {
        this.access = access;
        this.revisions = revisions;
        this.bookings = bookings;
        this.deletions = deletions;
        this.database = database;
        this.json = json;
    }

    static Map<String, Leg> legs(Client client)
    {
        var result = new LinkedHashMap<String, Leg>();
        for (var pair : BookingModel.allLegs(client))
            result.put(pair.getTransaction().getUUID(), new Leg(pair, BookingModel.draft(pair)));
        return result;
    }

    static List<Change> diff(Map<String, Leg> before, Map<String, Leg> after, Map<String, Source> evidence,
                    Map<String, String> fileNames, java.util.Set<String> aiFiles)
    {
        var keys = new LinkedHashSet<>(before.keySet());
        keys.addAll(after.keySet());
        var result = new ArrayList<Change>();
        for (String id : keys)
        {
            Leg old = before.get(id);
            Leg current = after.get(id);
            if (old != null && current != null && old.draft().equals(current.draft())
                            && old.pair().getTransaction().getShares() == current.pair().getTransaction().getShares())
                continue;
            var pair = (current == null ? old : current).pair();
            String owner = pair.getOwner() instanceof Account account ? account.getName() : ((Portfolio) pair.getOwner()).getName();
            Source source = evidence.get(id);
            String file = source == null ? pair.getTransaction().getSource() : fileNames.get(source.fileId());
            if (source == null && file != null)
            {
                var matches = fileNames.entrySet().stream().filter(entry -> entry.getValue().equals(file)).toList();
                if (matches.size() == 1)
                    source = new Source(matches.getFirst().getKey(), 0);
            }
            result.add(new Change(id, owner, old == null ? null : old.draft(), current == null ? null : current.draft(),
                            source, file, source != null && aiFiles.contains(source.fileId()), ReconciliationBookingAmounts.display(old),
                            ReconciliationBookingAmounts.display(current), null));
        }
        return List.copyOf(result);
    }

    void apply(Client client, Action action, Map<String, Source> evidence)
    {
        if (action.type() == null)
            throw new IllegalArgumentException("Select a correction type");
        var before = legs(client);
        switch (action.type())
        {
            case CREATE, EDIT -> {
                var existing = action.type() == ActionType.EDIT ? requireLeg(before, action.transactionId()).pair() : null;
                var applied = BookingModel.apply(client, action.draft(), existing);
                applied.legs().forEach(leg -> evidence.put(leg.getTransaction().getUUID(), action.source()));
            }
            case DELETE -> requireLeg(before, action.transactionId()).pair().deleteTransaction(client);
            case LINK_TRANSFER -> {
                link(before, action.transactionId(), action.counterpartId());
                evidence.putIfAbsent(action.transactionId(), action.source());
                return;
            }
            case CASH_ADJUSTMENT, POSITION_ADJUSTMENT -> adjust(client, action);
            case SPLIT -> split(client, action.corporate());
            case EXCHANGE -> exchange(client, action.corporate());
        }
        var changed = diff(before, legs(client), Map.of(), Map.of(), java.util.Set.of());
        changed.forEach(row -> evidence.put(row.transactionId(), action.source()));
    }

    private static Leg requireLeg(Map<String, Leg> legs, String id)
    {
        var leg = legs.get(id);
        if (leg == null)
            throw new IllegalArgumentException("The booking is no longer available in this preview");
        return leg;
    }

    static void link(Map<String, Leg> legs, String withdrawalId, String depositId)
    {
        var source = requireLeg(legs, withdrawalId).pair().withAccountTransaction().orElseThrow(
                        () -> new IllegalArgumentException("Choose a cash withdrawal"));
        var target = requireLeg(legs, depositId).pair().withAccountTransaction().orElseThrow(
                        () -> new IllegalArgumentException("Choose a cash deposit"));
        var out = source.getTransaction();
        var in = target.getTransaction();
        if (source.getOwner().getUUID().equals(target.getOwner().getUUID())
                        || out.getType() != AccountTransaction.Type.REMOVAL || in.getType() != AccountTransaction.Type.DEPOSIT
                        || !CsvTransferMatcher.standalone(out) || !CsvTransferMatcher.standalone(in)
                        || !out.getMonetaryAmount().equals(in.getMonetaryAmount()))
            throw new IllegalArgumentException("The bookings are not an unlinked same-currency transfer");
        ClientReconstruction.accountTransfer((Account) source.getOwner(), out, (Account) target.getOwner(), in);
    }

    private static void adjust(Client client, Action action)
    {
        Control control = action.control();
        if (control == null)
            throw new IllegalArgumentException("A statement value is required");
        boolean position = action.type() == ActionType.POSITION_ADJUSTMENT;
        if (position != !ImportedItemSupport.blank(control.securityId()))
            throw new IllegalArgumentException("The adjustment must match the statement value type");
        BigDecimal difference = expected(control).subtract(value(client, control));
        if (difference.signum() == 0)
            return;
        String suppliedCost = action.draft() == null ? null : action.draft().amount();
        boolean unknownCost = ImportedItemSupport.blank(suppliedCost);
        if (position && findControlSecurity(client, control) == null)
        {
            var description = action.corporate();
            if (description == null || !control.securityId().matches("[A-Z]{2}[A-Z0-9]{9}[0-9]")
                            || ImportedItemSupport.blank(description.targetName()) || description.targetName().length() > 500)
                throw new IllegalArgumentException("Provide a name for the new statement security");
            var depot = ImportedItemSupport.portfolio(client, control.ownerId());
            String currency = depot.getReferenceAccount() == null ? client.getBaseCurrency()
                            : depot.getReferenceAccount().getCurrencyCode();
            if (action.draft() != null && !ImportedItemSupport.blank(action.draft().currency()))
                currency = action.draft().currency();
            var security = new Security(description.targetName(), currency);
            security.setIsin(control.securityId());
            client.addSecurity(security);
        }
        String note = position ? "Statement position adjustment" + (unknownCost ? " (acquisition cost unknown)" : "")
                        : "Statement balance adjustment (underlying booking unknown)";
        String type = position ? (difference.signum() > 0 ? "DELIVERY_INBOUND" : "DELIVERY_OUTBOUND")
                        : (difference.signum() > 0 ? "DEPOSIT" : "WITHDRAWAL");
        applyDraft(client, type, control.date().atTime(23, 59, 59), position ? null : control.ownerId(),
                        position ? control.ownerId() : null,
                        position ? findControlSecurity(client, control).getUUID() : null, unit(client, control),
                        position ? (unknownCost ? "0" : suppliedCost) : difference.abs().toPlainString(),
                        position ? difference.abs().toPlainString() : null, note);
    }

    private static void split(Client client, CorporateAction action)
    {
        requireCorporate(action);
        var security = ImportedItemSupport.security(client, action.securityId());
        var portfolio = ImportedItemSupport.portfolio(client, action.portfolioId());
        var numerator = positive(action.numerator());
        var denominator = positive(action.denominator());
        // The desktop StockSplitModel at d0b627643 rescales earlier shares. A reconciliation
        // targets one depot whose history still needs correction, plus its linked transfer legs.
        if (!action.quotesAlreadyAdjusted())
            throw new IllegalArgumentException("Confirm that historical quotes are already split-adjusted");
        var affected = BookingModel.allLegs(client).stream().filter(leg -> leg.getTransaction().getSecurity() == security
                        && belongsToSplit(leg, portfolio)
                        && leg.getTransaction().getDateTime().toLocalDate().isBefore(action.date())
                        && leg.getTransaction().getShares() > 0).toList();
        if (affected.isEmpty())
            throw new IllegalArgumentException("No earlier share quantities can be adjusted");
        for (var leg : affected)
        {
            var transaction = leg.getTransaction();
            transaction.setShares(BigDecimal.valueOf(transaction.getShares()).multiply(numerator)
                            .divide(denominator, 0, RoundingMode.HALF_EVEN).longValueExact());
        }
    }

    private static boolean belongsToSplit(TransactionPair<?> leg, Portfolio portfolio)
    {
        return switch (leg.getTransaction().getCrossEntry())
        {
            case BuySellEntry entry -> entry.getPortfolio() == portfolio;
            case PortfolioTransferEntry entry -> entry.getSourcePortfolio() == portfolio
                            || entry.getTargetPortfolio() == portfolio;
            case null, default -> leg.getOwner() == portfolio;
        };
    }

    private static void exchange(Client client, CorporateAction action)
    {
        requireCorporate(action);
        var original = ImportedItemSupport.security(client, action.securityId());
        var control = new Control(action.portfolioId(), original.getUUID(), action.date(), "0", null);
        BigDecimal qty = value(client, control);
        if (qty.signum() <= 0)
            throw new IllegalArgumentException("No positive position on the effective date");
        BigDecimal replacement = qty.multiply(positive(action.numerator())).divide(positive(action.denominator()),
                        Values.Share.precision(), RoundingMode.HALF_EVEN);
        if (ImportedItemSupport.blank(action.cost()) || decimal(action.cost()).signum() < 0)
            throw new IllegalArgumentException("Provide the documented acquisition cost to carry over");
        Security target;
        if (ImportedItemSupport.blank(action.targetSecurityId()))
        {
            if (ImportedItemSupport.blank(action.targetName()) || action.targetName().length() > 500
                            || action.targetIsin() == null || !action.targetIsin().matches("[A-Z]{2}[A-Z0-9]{9}[0-9]")
                            || client.getSecurities().stream().anyMatch(s -> action.targetIsin().equals(s.getIsin())))
                throw new IllegalArgumentException("Provide a new name and a unique ISIN");
            target = new Security(action.targetName(), original.getCurrencyCode());
            target.setIsin(action.targetIsin());
            client.addSecurity(target);
        }
        else
            target = ImportedItemSupport.security(client, action.targetSecurityId());
        if (target == original || !target.getCurrencyCode().equals(original.getCurrencyCode()))
            throw new IllegalArgumentException("Choose a different security with the same currency");
        applyDraft(client, "DELIVERY_OUTBOUND", action.date().atTime(23, 59, 58), null, action.portfolioId(),
                        original.getUUID(), original.getCurrencyCode(), action.cost(), qty.toPlainString(), "ISIN exchange");
        applyDraft(client, "DELIVERY_INBOUND", action.date().atTime(23, 59, 59), null, action.portfolioId(),
                        target.getUUID(), target.getCurrencyCode(), action.cost(), replacement.toPlainString(), "ISIN exchange");
    }

    private static void requireCorporate(CorporateAction action)
    {
        if (action == null || action.date() == null)
            throw new IllegalArgumentException("An effective date and split ratio are required");
    }

    private static BigDecimal positive(String value)
    {
        if (ImportedItemSupport.blank(value))
            throw new IllegalArgumentException("Provide a positive split ratio");
        var number = decimal(value);
        if (number.signum() <= 0)
            throw new IllegalArgumentException("Provide a positive split ratio");
        return number;
    }

    private static BigDecimal decimal(String value)
    {
        if (value == null || !value.matches("[+-]?[0-9]{1,16}(?:\\.[0-9]{1,8})?"))
            throw new IllegalArgumentException("Enter a decimal value with up to eight decimal places");
        return new BigDecimal(value);
    }

    private static void applyDraft(Client client, String type, LocalDateTime date, String account, String portfolio,
                    String security, String currency, String amount, String shares, String note)
    {
        BookingModel.apply(client, new BookingModel.Draft(type, date, account, portfolio, security, null, null, currency,
                        amount, null, shares, null, null, null, null, null, note, null, null, null), null);
    }

    static void applySpinOff(Client client, SpinOff spinOff, String fileName, Map<String, Source> evidence)
    {
        var depot = ImportedItemSupport.portfolio(client, spinOff.portfolioId());
        if (depot.getTransactions().stream().anyMatch(tx -> tx.getType() == PortfolioTransaction.Type.DELIVERY_INBOUND
                        && tx.getSecurity() != null && spinOff.isin().equals(tx.getSecurity().getIsin())
                        && spinOff.date().equals(tx.getDateTime().toLocalDate())))
            throw new IllegalArgumentException("There is already a delivery for this security on the spin-off date.");
        var security = findSecurity(client, spinOff.isin());
        if (security == null)
        {
            String currency = depot.getReferenceAccount() == null ? client.getBaseCurrency()
                            : depot.getReferenceAccount().getCurrencyCode();
            security = new Security(spinOff.securityName(), currency);
            security.setIsin(spinOff.isin());
            client.addSecurity(security);
        }
        var rows = spinOff.lines().stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(", "));
        var draft = new BookingModel.Draft("DELIVERY_INBOUND", spinOff.date().atStartOfDay(), null, spinOff.portfolioId(),
                        security.getUUID(), null, null, security.getCurrencyCode(), "0", null, spinOff.shares().toPlainString(),
                        null, null, null, null, null, "Statement position adjustment (acquisition cost unknown) · "
                                        + fileName + " · " + rows, null, null, null);
        var applied = BookingModel.apply(client, draft, null);
        applied.legs().forEach(leg -> evidence.put(leg.getTransaction().getUUID(), spinOff.source()));
    }

    static Comparison compare(Client before, Client after, Control control)
    {
        BigDecimal end = value(after, control);
        BigDecimal expected = control.expected() == null ? null : expected(control);
        boolean cash = ImportedItemSupport.blank(control.securityId());
        String owner = cash ? ImportedItemSupport.account(after, control.ownerId()).getName()
                        : ImportedItemSupport.portfolio(after, control.ownerId()).getName();
        var matched = cash ? null : findControlSecurity(after, control);
        String security = cash ? null : matched == null ? control.securityId() : matched.getName();
        return new Comparison(owner, security, cash ? unit(after, control) : "shares", control.date(), value(before, control), end,
                        expected, expected == null ? null : expected.subtract(end), control.source());
    }

    static BigDecimal expected(Control control)
    {
        if (control.date() == null || ImportedItemSupport.blank(control.expected()) || control.expected().length() > 40)
            throw new IllegalArgumentException("Provide the statement date and value");
        int precision = ImportedItemSupport.blank(control.securityId()) ? Values.Amount.precision() : Values.Share.precision();
        return decimal(control.expected()).setScale(precision, RoundingMode.UNNECESSARY);
    }

    private static String unit(Client client, Control control)
    {
        return ImportedItemSupport.blank(control.securityId())
                        ? ImportedItemSupport.account(client, control.ownerId()).getCurrencyCode()
                        : findControlSecurity(client, control).getCurrencyCode();
    }

    static BigDecimal value(Client client, Control control)
    {
        if (control.date() == null)
            throw new IllegalArgumentException("Provide the statement date");
        if (ImportedItemSupport.blank(control.securityId()))
        {
            var account = ImportedItemSupport.account(client, control.ownerId());
            return BigDecimal.valueOf(account.getCurrentAmount(control.date().plusDays(1).atStartOfDay()), Values.Amount.precision());
        }
        var portfolio = ImportedItemSupport.portfolio(client, control.ownerId());
        var security = findControlSecurity(client, control);
        if (security == null)
            return BigDecimal.ZERO.setScale(Values.Share.precision());
        var snapshot = PortfolioSnapshot.create(portfolio, new CurrencyConverterImpl(new ExchangeRateProviderFactory(client),
                        security.getCurrencyCode()), control.date());
        var position = snapshot.getPositionsBySecurity().get(security);
        return BigDecimal.valueOf(position == null ? 0 : position.getShares(), Values.Share.precision());
    }

    private static Security findControlSecurity(Client client, Control control)
    {
        String key = control.securityId();
        if (ImportedItemSupport.blank(key))
            return null;
        var byId = client.getSecurities().stream().filter(security -> key.equals(security.getUUID())).findFirst();
        if (byId.isPresent())
            return byId.get();
        boolean isin = key.matches("(?i)[A-Z]{2}[A-Z0-9]{9}[0-9]");
        boolean wkn = key.matches("(?i)[A-Z0-9]{6}");
        var selected = StatementSecurityResolver.resolve(client, isin ? key : null, wkn ? key : null,
                        null, control.ownerId(), control.date());
        if (selected != null || isin)
            return selected;
        return StatementSecurityResolver.resolve(client, null, null, key, control.ownerId(), control.date());
    }

    static Security findSecurity(Client client, String key)
    {
        if (ImportedItemSupport.blank(key))
            return null;
        var matches = client.getSecurities().stream().filter(value -> key.equals(value.getUUID())
                        || key.equalsIgnoreCase(value.getIsin()) || key.equalsIgnoreCase(value.getTickerSymbol())
                        || key.equalsIgnoreCase(value.getWkn())).toList();
        if (matches.size() > 1)
            throw new IllegalArgumentException("The security identifier is ambiguous");
        return matches.isEmpty() ? null : matches.getFirst();
    }

    @Transactional
    public Result commit(UUID workspace, UUID runId, Plan plan)
    {
        access.currentVersion(workspace.toString());
        revisions.validateExpected(workspace, plan.snapshot().dataVersion());
        var removed = new LinkedHashSet<String>();
        var touched = new LinkedHashSet<UUID>();
        var relinkedEvents = new java.util.IdentityHashMap<Object, UUID>();
        for (Change change : plan.changes())
        {
            if (change.before() == null)
                continue;
            var event = bookings.eventFor(workspace, change.transactionId());
            if (change.after() == null)
                removed.add(event.toString());
            else if (!change.before().type().equals(change.after().type()))
            {
                var cross = plan.after().get(change.transactionId()).pair().getTransaction().getCrossEntry();
                if (relinkedEvents.putIfAbsent(cross, event) != null)
                    removed.add(event.toString());
            }
            else
            {
                var leg = plan.after().get(change.transactionId()).pair();
                bookings.persistLeg(workspace, event, leg);
                if (touched.add(event))
                    database.update(ECONOMIC_EVENTS).set(ECONOMIC_EVENTS.EVENT_TIME, change.after().dateTime())
                                    .set(ECONOMIC_EVENTS.VERSION, ECONOMIC_EVENTS.VERSION.plus(1L))
                                    .where(ECONOMIC_EVENTS.ID.eq(event)).execute();
            }
        }
        var removedIds = List.copyOf(removed);
        for (int start = 0; start < removedIds.size(); start += 200)
            deletions.deleteEvents(workspace, new TransactionDeletionService.Request(
                            removedIds.subList(start, Math.min(start + 200, removedIds.size()))));
        access.commit(workspace.toString(), plan.snapshot().dataVersion(), plan.snapshot().classificationToken(), plan.client());
        long version = revisions.advance(workspace);
        database.insertInto(DSL.table("reconciliation_audit")).columns(DSL.field("id"), DSL.field("workspace_id"),
                        DSL.field("user_id"), DSL.field("data_version"), DSL.field("change_count"),
                        DSL.field("changes_json"), DSL.field("consents_json"))
                        .values(runId, workspace, WorkspaceService.currentUserId(), version, plan.changes().size(), encode(plan.changes()),
                                        encode(plan.consents())).execute();
        return new Result(runId, version, plan.changes().size());
    }

    Result recordedResult(UUID workspace, UUID runId)
    {
        var version = DSL.field("data_version", Long.class);
        var count = DSL.field("change_count", Integer.class);
        return database.select(version, count).from(DSL.table("reconciliation_audit"))
                        .where(DSL.field("id", UUID.class).eq(runId))
                        .and(DSL.field("workspace_id", UUID.class).eq(workspace))
                        .and(DSL.field("user_id", UUID.class).eq(WorkspaceService.currentUserId()))
                        .fetchOne(row -> new Result(runId, row.value1(), row.value2()));
    }

    private String encode(Object value)
    {
        try
        {
            return json.writeValueAsString(value);
        }
        catch (JsonProcessingException e)
        {
            throw new IllegalStateException("Could not record reconciliation audit", e);
        }
    }
}
