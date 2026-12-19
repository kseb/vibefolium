package name.abuchen.portfolio.headless;

import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Security;

/** Conservative, offline read model. Instrument breadth never depends on portfolio targets. */
final class InvestmentVehicleClassifier
{
    enum Type
    {
        BROAD_MARKET_ETF, REGIONAL_BROAD_ETF, COUNTRY_BROAD_ETF,
        SECTOR_ETF, THEMATIC_ETF, OTHER_ETF, INDIVIDUAL_EQUITY, DERIVATIVE, OTHER
    }

    private static final Pattern FUND_SHARE_CLASS = Pattern.compile(
                    "^(.+) ([a-z]{3}) (acc|dist|accumulating|distributing)$"); //$NON-NLS-1$
    private static final Set<String> ISO_CURRENCIES = Currency.getAvailableCurrencies().stream()
                    .map(currency -> currency.getCurrencyCode().toLowerCase(Locale.ROOT))
                    .collect(Collectors.toUnmodifiableSet());
    private static final String GLOBAL_INDEX = "msci (world|acwi|all country world)( imi)?|ftse (all world|global all cap)|total world (stock|market)"; //$NON-NLS-1$
    private static final String REGIONAL_INDEX = "msci (europe|emerging markets|em|pacific|asia( pacific)?)( imi)?|" + //$NON-NLS-1$
                        "stoxx (europe )?600|ftse (developed europe|developed asia pacific|emerging)( all cap)?"; //$NON-NLS-1$
    private static final String COUNTRY_INDEX = "s p 500|sp 500|s p 1500|russell (1000|3000)|total (us |u s )?(stock|market)|" + //$NON-NLS-1$
                        "msci (japan|china|china a|india|usa|canada|australia|germany|france|uk|korea|brazil|taiwan|switzerland)( imi)?|" + //$NON-NLS-1$
                        "ftse (japan|china|uk all share)|topix|csi 300"; //$NON-NLS-1$
    private static final String THEMATIC_TERMS = "thematic|theme|cyber security|cybersecurity|cyb sec|healthc innov|robotics|automation|innovation|clean energy|" + //$NON-NLS-1$
                        "artificial intelligence|ai|defen[cs]e|water|digital|cloud|blockchain|metaverse|space|gaming|battery|batteries|hydrogen|solar"; //$NON-NLS-1$

    private final Client client;

    InvestmentVehicleClassifier(Client client) { this.client = client; }

    Type classify(Security security)
    {
        return classify(security, instrumentType(security), false);
    }

    Type profile(Security security)
    {
        String type = instrumentType(security);
        return switch (declaredKind(type))
        {
            case STOCK -> Type.INDIVIDUAL_EQUITY;
            case DERIVATIVE -> Type.DERIVATIVE;
            case BOND, CRYPTO, ETC_OR_ETN -> Type.OTHER;
            default -> classify(security, type, true);
        };
    }

    @SuppressWarnings("nls")
    private Type classify(Security security, String instrumentType, boolean forDisplay)
    {
        String name = normalize(security.getName());
        if (name.matches("^(call|put|long) [0-9].*") || matches(instrumentType + " " + name,
                        "derivative|warrants?|options?|optionsschein|futures?|cfd|certificates?|zertifikat|turbo|knock out|" +
                        "opt|leveraged|leverage|inverse|short|daily [23]x|[23]x|[23] x|[23]xs|[23]xl|ultra|ultrapro|ultrashort|double|triple"))
            return Type.DERIVATIVE;
        if (matches(instrumentType, "equity|common stock|depositary receipt|adr")) return Type.INDIVIDUAL_EQUITY;
        Kind declared = forDisplay ? declaredKind(instrumentType) : Kind.UNKNOWN;
        boolean declaredFund = declared == Kind.FUND || declared == Kind.ETF;
        if (!declaredFund && matches(name, "etn|etc")) return Type.OTHER;

        boolean officialFund = client.getTaxonomies().stream().filter(t -> AutomaticTaxonomy.SOURCE.equals(t.getSource()))
                        .flatMap(t -> t.getAllClassifications().stream()).flatMap(c -> c.getAssignments().stream())
                        .filter(a -> a.getInvestmentVehicle().equals(security) && a.getWeight() > 0)
                        .anyMatch(a -> "AUTO".equals(a.getData(ClassificationMetadata.SOURCE_TYPE))
                                        && List.of("FUND_HOLDINGS", "BENCHMARK", "FUND_ALLOCATION")
                                                        .contains(String.valueOf(a.getData(ClassificationMetadata.EXPOSURE_BASIS))));
        if (!forDisplay && !instrumentType.isBlank() && !matches(instrumentType, "etf|mutualfund|fund")) return Type.OTHER;
        boolean fund = declaredFund || matches(instrumentType, "etf|mutualfund|fund") || officialFund
                        || forDisplay && hasFundShareClass(name)
                        || matches(name, "etf|ucits|ishares|ishs|isiv|xtrackers|xtrack|lyxor|ubsmsci")
                        || matches(name, "amundi|vanguard") && matches(name, "msci|ftse|s p|stoxx");
        if (!fund)
            return matches(name, "inc|corp|corporation|plc|adr|aktie|ltd") || !forDisplay && equityExposure(security)
                            ? Type.INDIVIDUAL_EQUITY : Type.OTHER;
        String benchmark = security.getProperties().filter(p -> List.of("benchmark", "index", "indexname")
                        .contains(normalize(p.getName()))).map(p -> normalize(p.getValue())).sorted()
                        .reduce("", (a, b) -> a + " " + b);
        String description = name + " " + benchmark;
        String index = benchmark.isBlank() ? name : benchmark.strip();
        if (matches(description, "semiconductors?|health care|healthcare|financials?|utilities|energy|industrials|" +
                        "materials|mining|real estate|technology|inftec|semi|consumer staples|consumer discretionary|communication services|sector|industry")
                        && !matches(description, "clean energy|healthcare innovation|health care innovation|healthc innov")) return Type.SECTOR_ETF;
        if (matches(description, THEMATIC_TERMS))
            return Type.THEMATIC_ETF;
        // A market-index substring inside a strategy product does not establish breadth.
        if (matches(description, "dividend|factor|momentum|quality|qual|value|growth|small cap|mid cap|minimum|volatility|" +
                        "esg|sri|screened|sustainable|climate|select|focused|concentrated|equal weight|buywrite|covered call|strategy|strategies"))
            return Type.OTHER_ETF;
        var sectors = exposures(security, AutomaticTaxonomy.SECTOR);
        sectors.keySet().retainAll(AutomaticTaxonomy.SECTOR.initialClassifications);
        if (sectors.values().stream().mapToInt(Integer::intValue).max().orElse(0) >= 7000) return Type.SECTOR_ETF;
        // Positive evidence is a recognized broad index family, never the word World alone.
        if (broadIndex(index, GLOBAL_INDEX))
            return Type.BROAD_MARKET_ETF;
        if (broadIndex(index, REGIONAL_INDEX))
            return Type.REGIONAL_BROAD_ETF;
        if (broadIndex(index, COUNTRY_INDEX))
            return Type.COUNTRY_BROAD_ETF;
        return Type.OTHER_ETF;
    }

    enum Kind
    {
        ETF, STOCK, BOND, FUND, ETC_OR_ETN, DERIVATIVE, CRYPTO, UNKNOWN
    }

    Kind kind(Security security)
    {
        String type = instrumentType(security);
        Kind declared = declaredKind(type);
        return declared == Kind.UNKNOWN ? inferKind(security, type) : declared;
    }

    @SuppressWarnings("nls")
    private static Kind declaredKind(String type)
    {
        return switch (type)
        {
            case "etf", "exchange traded fund" -> Kind.ETF;
            case "equity", "stock", "common stock", "depositary receipt", "adr" -> Kind.STOCK;
            case "bond", "bonds", "debt", "fixed income" -> Kind.BOND;
            case "mutualfund", "mutual fund", "fund" -> Kind.FUND;
            case "etc", "etn", "exchange traded commodity", "exchange traded note" -> Kind.ETC_OR_ETN;
            case "derivative", "option", "warrant", "future", "futures", "cfd", "certificate" -> Kind.DERIVATIVE;
            case "cryptocurrency", "crypto" -> Kind.CRYPTO;
            default -> Kind.UNKNOWN;
        };
    }

    @SuppressWarnings("nls")
    private Kind inferKind(Security security, String instrumentType)
    {
        String name = normalize(security.getName());
        if (matches(name, "etn|etc"))
            return Kind.ETC_OR_ETN;
        if (matches(name, "etf"))
            return Kind.ETF;
        return switch (classify(security, instrumentType, true))
        {
            case INDIVIDUAL_EQUITY -> Kind.STOCK;
            case DERIVATIVE -> Kind.DERIVATIVE;
            case BROAD_MARKET_ETF, REGIONAL_BROAD_ETF, COUNTRY_BROAD_ETF, SECTOR_ETF, THEMATIC_ETF, OTHER_ETF ->
                            hasFundShareClass(name) ? Kind.ETF : Kind.FUND;
            case OTHER -> Kind.UNKNOWN;
        };
    }

    // A name-only ETF inference is limited to display. The optimizer still uses classify(Security).
    private static boolean hasFundShareClass(String name)
    {
        var shareClass = FUND_SHARE_CLASS.matcher(name);
        if (!shareClass.matches() || !ISO_CURRENCIES.contains(shareClass.group(2)))
            return false;
        String product = shareClass.group(1);
        return matches(product, GLOBAL_INDEX) || matches(product, REGIONAL_INDEX) || matches(product, COUNTRY_INDEX)
                        || matches(product, "global|world") && matches(product, THEMATIC_TERMS); //$NON-NLS-1$
    }

    @SuppressWarnings("nls")
    private static String instrumentType(Security security)
    {
        return security.getProperties()
                        .filter(p -> List.of("quotetype", "securitytype", "instrumenttype").contains(normalize(p.getName())))
                        .map(p -> normalize(p.getValue())).filter(value -> !value.isBlank()).sorted().findFirst().orElse("");
    }

    private boolean equityExposure(Security security)
    { return exposures(security, AutomaticTaxonomy.ASSET_CLASS).getOrDefault("Equity", 0) == 10000; }

    private Map<String, Integer> exposures(Security security, AutomaticTaxonomy type)
    {
        Map<String, Integer> values = new LinkedHashMap<>();
        client.getTaxonomies().stream().filter(t -> type.externalId().equals(t.getId()) && AutomaticTaxonomy.SOURCE.equals(t.getSource()))
                        .flatMap(t -> t.getAllClassifications().stream()).filter(c -> c.getChildren().isEmpty() && !"Other".equals(c.getName()))
                        .forEach(c -> c.getAssignments().stream().filter(a -> a.getInvestmentVehicle().equals(security) && a.getWeight() > 0)
                                        .forEach(a -> values.merge(c.getName(), a.getWeight(), Integer::sum)));
        return values;
    }

    private static boolean broadIndex(String value, String alternatives)
    {
        var match = Pattern.compile("\\b(?:" + alternatives + ")\\b").matcher(value);
        if (!match.find()) return false;
        // Unknown qualifiers after the index are not evidence of a broad fund.
        // Permit only conventional fund/share-class/currency descriptors.
        String prefix = value.substring(0, match.start()).strip();
        if (!prefix.matches("(?:(?:ishares|ishs|ishsiv|isiv|amundi|lyxor|vanguard|xtrackers|xtrack|spdr|ubs|hsbc|invesco|dws|" +
                        "core|prime|i|ii|iii|iv|v|vi|vii) ?)*")) return false;
        return value.substring(match.end()).strip().matches(
                        "(?:(?:ucits|uc|etf|fund|index|usd|eur|gbp|jpy|chf|acc|dist|accumulating|distributing|" +
                        "hedged|unhedged|swap|sw|ii|i|a|b|c|d|1c|1d|1|2|3|dr|de|ireland|ie|imi|net|tr) ?)*");
    }

    private static boolean matches(String value, String alternatives)
    { return Pattern.compile("\\b(?:" + alternatives + ")\\b").matcher(value).find(); }
    private static String normalize(String value)
    { return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").strip(); }
}
