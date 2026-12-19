package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.ReconciliationModel.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Transaction.Unit;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

final class ReconciliationBookingAmounts
{
    private static final Pattern DECIMAL_AMOUNT = Pattern.compile("\\+?[0-9]{1,19}(?:\\.[0-9]{1,2})?"); //$NON-NLS-1$

    private static final String INVALID_AMOUNT = "Invalid amount."; //$NON-NLS-1$

    private ReconciliationBookingAmounts()
    {
    }

    record Override(long booked, long taxes, long fees, Source source)
    {
        static Override parse(AmountEditRequest request, Source source)
        {
            long booked = parseAmount(request.booked());
            long taxes = parseAmount(request.taxes());
            long fees = parseAmount(request.fees());
            try
            {
                Math.addExact(booked, Math.addExact(taxes, fees));
            }
            catch (ArithmeticException e)
            {
                throw new IllegalArgumentException(INVALID_AMOUNT, e);
            }
            return new Override(booked, taxes, fees, source);
        }
    }

    private static long parseAmount(String amount)
    {
        if (amount == null || !DECIMAL_AMOUNT.matcher(amount).matches())
            throw new IllegalArgumentException(INVALID_AMOUNT);
        try
        {
            return BookingModel.scaled(amount, Values.Amount.precision(), true);
        }
        catch (IllegalArgumentException e)
        {
            throw new IllegalArgumentException(INVALID_AMOUNT, e);
        }
    }

    static BookingAmounts display(ReconciliationChanges.Leg leg)
    {
        if (leg == null)
            return null;
        var tx = leg.pair().getTransaction();
        if (tx.getCrossEntry() instanceof BuySellEntry trade)
            tx = trade.getPortfolioTransaction();
        if (tx.getCurrencyCode() == null)
            return null;

        boolean hasGross = switch (leg.draft().type())
        {
            case "INTEREST", "DIVIDEND", "BUY", "SELL" -> true; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            default -> false;
        };
        return new BookingAmounts(money(tx.getMonetaryAmount()),
                        hasGross ? money(tx.getGrossValue()) : null,
                        money(tx.getUnitSum(Unit.Type.TAX)),
                        money(tx.getUnitSum(Unit.Type.FEE)));
    }

    private static BookingMoney money(Money money)
    {
        return new BookingMoney(BookingModel.amount(money.getAmount()), money.getCurrencyCode());
    }

    static Map<String, List<String>> targets(Set<String> existing, Map<String, ReconciliationChanges.Leg> current,
                    Map<String, Source> evidence, boolean importOnly)
    {
        var targets = new LinkedHashMap<String, List<String>>();
        current.forEach((id, leg) -> {
            String key = key(existing.contains(id), id, leg, evidence.get(id), importOnly);
            if (key != null)
                targets.computeIfAbsent(key, ignored -> new ArrayList<>()).add(id);
        });
        return targets;
    }

    private static String key(boolean existing, String id, ReconciliationChanges.Leg leg, Source source,
                    boolean importOnly)
    {
        if (!(leg.pair().getTransaction() instanceof AccountTransaction tx) || tx.getCrossEntry() != null
                        || tx.getCurrencyCode() == null
                        || tx.getType() != AccountTransaction.Type.INTEREST && tx.getType() != AccountTransaction.Type.DIVIDENDS
                        || tx.getUnits().anyMatch(unit -> unit.getForex() != null || unit.getType() == Unit.Type.GROSS_VALUE))
            return null;
        if (existing)
            return importOnly ? null : id;
        if (source == null || source.line() <= 0)
            return null;

        var draft = leg.draft();
        String identity = String.join("|", source.fileId(), Integer.toString(source.line()), draft.accountId(), //$NON-NLS-1$
                        draft.type(), draft.dateTime().toString(), draft.securityId(), draft.currency());
        return UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString();
    }

    static void apply(ReconciliationChanges.Leg leg, Override edit)
    {
        var tx = (AccountTransaction) leg.pair().getTransaction();
        tx.setAmount(edit.booked());
        replaceCharge(tx, Unit.Type.TAX, edit.taxes());
        replaceCharge(tx, Unit.Type.FEE, edit.fees());
    }

    private static void replaceCharge(AccountTransaction tx, Unit.Type type, long amount)
    {
        if (tx.getUnitSum(type).getAmount() == amount)
            return;
        tx.removeUnits(type);
        if (amount > 0)
            tx.addUnit(new Unit(type, Money.of(tx.getCurrencyCode(), amount)));
    }
}
