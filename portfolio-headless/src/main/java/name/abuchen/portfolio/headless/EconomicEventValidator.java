package name.abuchen.portfolio.headless;

import java.util.List;
import java.util.Objects;

final class EconomicEventValidator
{
    record Leg(String kind, String type, String securityId, long shares)
    {
    }

    void validate(String eventType, List<Leg> legs)
    {
        switch (eventType)
        {
            case "BUY", "SELL" -> validateBuySell(eventType, legs); //$NON-NLS-1$ //$NON-NLS-2$
            case "ACCOUNT_TRANSFER" -> validateTransfer(legs, "ACCOUNT", false); //$NON-NLS-1$ //$NON-NLS-2$
            case "PORTFOLIO_TRANSFER" -> validateTransfer(legs, "PORTFOLIO", true); //$NON-NLS-1$ //$NON-NLS-2$
            default -> {
                if (legs.size() != 1 || !"STANDALONE".equals(roleFor(eventType, legs.getFirst()))) //$NON-NLS-1$
                    throw new IllegalArgumentException("Invalid standalone economic event shape: " + eventType); //$NON-NLS-1$
            }
        }
    }

    private static void validateBuySell(String eventType, List<Leg> legs)
    {
        if (legs.size() != 2 || legs.stream().filter(leg -> "ACCOUNT".equals(leg.kind())).count() != 1 //$NON-NLS-1$
                        || legs.stream().filter(leg -> "PORTFOLIO".equals(leg.kind())).count() != 1 //$NON-NLS-1$
                        || legs.stream().anyMatch(leg -> !eventType.equals(leg.type())))
            throw new IllegalArgumentException("Invalid " + eventType + " economic event shape"); //$NON-NLS-1$ //$NON-NLS-2$
        Leg account = legs.stream().filter(leg -> "ACCOUNT".equals(leg.kind())).findFirst().orElseThrow(); //$NON-NLS-1$
        Leg portfolio = legs.stream().filter(leg -> "PORTFOLIO".equals(leg.kind())).findFirst().orElseThrow(); //$NON-NLS-1$
        if (!Objects.equals(account.securityId(), portfolio.securityId()))
            throw new IllegalArgumentException(eventType + " legs reference different securities"); //$NON-NLS-1$
    }

    private static void validateTransfer(List<Leg> legs, String kind, boolean securityAndShares)
    {
        if (legs.size() != 2 || legs.stream().anyMatch(leg -> !kind.equals(leg.kind()))
                        || legs.stream().filter(leg -> "TRANSFER_OUT".equals(leg.type())).count() != 1 //$NON-NLS-1$
                        || legs.stream().filter(leg -> "TRANSFER_IN".equals(leg.type())).count() != 1) //$NON-NLS-1$
            throw new IllegalArgumentException("Invalid " + kind + " transfer event shape"); //$NON-NLS-1$ //$NON-NLS-2$
        if (securityAndShares && (!Objects.equals(legs.get(0).securityId(), legs.get(1).securityId())
                        || legs.get(0).shares() != legs.get(1).shares()))
            throw new IllegalArgumentException("Portfolio transfer legs have incompatible security or shares"); //$NON-NLS-1$
    }

    private static String roleFor(String eventType, Leg leg)
    {
        return switch (eventType)
        {
            case "DIVIDEND", "DEPOSIT", "WITHDRAWAL", "INTEREST", "INTEREST_CHARGE", "FEES", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                            "FEES_REFUND", "TAXES", "TAX_REFUND" -> "ACCOUNT".equals(leg.kind()) ? "STANDALONE" : null; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            case "DELIVERY_INBOUND", "DELIVERY_OUTBOUND" -> "PORTFOLIO".equals(leg.kind()) ? "STANDALONE" : null; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            default -> null;
        };
    }
}
