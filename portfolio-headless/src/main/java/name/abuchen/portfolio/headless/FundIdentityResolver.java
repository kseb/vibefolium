package name.abuchen.portfolio.headless;

import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Component;

@Component
class FundIdentityResolver
{
    private final OpenFigiIsinResolver openFigi;

    FundIdentityResolver(OpenFigiIsinResolver openFigi)
    {
        this.openFigi = openFigi;
    }

    boolean isEligibleFund(ClassificationSecurity security)
    {
        return YahooIsinSymbolResolver.validIsin(security.isin())
                        && !YahooIsinSymbolResolver.looksLikeDerivative(security.name())
                        && !looksLikeNonFundProduct(security.name())
                        && OfficialFundFactsheetClassificationProvider.looksLikeFund(security);
    }

    List<Listing> resolve(ClassificationSecurity security) throws ClassificationProviderException
    {
        if (!isEligibleFund(security)) return List.of();
        return openFigi.resolve(security).stream()
                        .map(value -> new Listing(value.ticker(), value.name(), value.exchange(), value.securityType()))
                        .toList();
    }

    private static boolean looksLikeNonFundProduct(String name)
    {
        String value = name == null ? "" : name.toLowerCase(Locale.ROOT); //$NON-NLS-1$
        return value.contains(" etn") || value.contains(" etc") || value.contains("certificate") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        || value.contains("zertifikat") || value.contains("warrant"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    record Listing(String ticker, String name, String exchange, String securityType) {}
}
