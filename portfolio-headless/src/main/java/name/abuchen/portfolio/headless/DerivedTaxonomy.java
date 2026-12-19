package name.abuchen.portfolio.headless;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.Classification.Assignment;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientReconstruction;
import name.abuchen.portfolio.model.InvestmentVehicle;
import name.abuchen.portfolio.model.Taxonomy;

/** Read-only views assembled from the reconstructed PP client. */
enum DerivedTaxonomy
{
    CURRENCY("portfolio-web:auto-currency", "Currency"), //$NON-NLS-1$ //$NON-NLS-2$
    INSTRUMENT_TYPE("portfolio-web:auto-instrument-type", "Instrument type"), //$NON-NLS-1$ //$NON-NLS-2$
    INSTRUMENT_PROFILE("portfolio-web:auto-instrument-profile", "Instrument profile"); //$NON-NLS-1$ //$NON-NLS-2$

    final String id;
    private final String name;

    DerivedTaxonomy(String id, String name)
    {
        this.id = id;
        this.name = name;
    }

    Taxonomy create(Client client)
    {
        Map<String, Bucket> buckets = new TreeMap<>();
        switch (this)
        {
            case CURRENCY -> {
                client.getAccounts().forEach(account -> addCurrency(buckets, account));
                client.getSecurities().forEach(security -> addCurrency(buckets, security));
            }
            case INSTRUMENT_TYPE -> {
                addCashAccounts(buckets, client);
                var classifier = new InvestmentVehicleClassifier(client);
                client.getSecurities().forEach(security -> {
                    var kind = classifier.kind(security);
                    String label = switch (kind)
                    {
                        case ETF -> "ETFs"; //$NON-NLS-1$
                        case STOCK -> "Individual stocks"; //$NON-NLS-1$
                        case BOND -> "Bonds"; //$NON-NLS-1$
                        case FUND -> "Other funds"; //$NON-NLS-1$
                        case ETC_OR_ETN -> "ETCs and ETNs"; //$NON-NLS-1$
                        case DERIVATIVE -> "Derivatives"; //$NON-NLS-1$
                        case CRYPTO -> "Cryptocurrencies"; //$NON-NLS-1$
                        case UNKNOWN -> null;
                    };
                    if (label != null)
                        add(buckets, key(kind), label, security);
                });
            }
            case INSTRUMENT_PROFILE -> {
                addCashAccounts(buckets, client);
                var classifier = new InvestmentVehicleClassifier(client);
                client.getSecurities().forEach(security -> {
                    var type = classifier.profile(security);
                    String label = switch (type)
                    {
                        case BROAD_MARKET_ETF -> "Global broad-market funds"; //$NON-NLS-1$
                        case REGIONAL_BROAD_ETF -> "Regional broad-market funds"; //$NON-NLS-1$
                        case COUNTRY_BROAD_ETF -> "Single-country broad-market funds"; //$NON-NLS-1$
                        case SECTOR_ETF -> "Sector funds"; //$NON-NLS-1$
                        case THEMATIC_ETF -> "Thematic funds"; //$NON-NLS-1$
                        case OTHER_ETF -> "Other funds"; //$NON-NLS-1$
                        case INDIVIDUAL_EQUITY -> "Individual stocks"; //$NON-NLS-1$
                        case DERIVATIVE -> "Derivatives and leveraged products"; //$NON-NLS-1$
                        case OTHER -> null;
                    };
                    if (label != null)
                        add(buckets, key(type), label, security);
                });
            }
        }

        Taxonomy taxonomy = ClientReconstruction.taxonomy(id, name);
        Classification root = new Classification(null, id + ":root", name, ""); //$NON-NLS-1$ //$NON-NLS-2$
        taxonomy.setRootNode(root);
        buckets.forEach((key, bucket) -> {
            Classification child = new Classification(root, id + ":" + key, bucket.name(), ""); //$NON-NLS-1$ //$NON-NLS-2$
            child.setRank(root.getChildren().size());
            root.addChild(child);
            bucket.vehicles().forEach(vehicle -> child.addAssignment(new Assignment(vehicle)));
        });
        return taxonomy;
    }

    private static void addCashAccounts(Map<String, Bucket> buckets, Client client)
    {
        client.getAccounts().forEach(account -> add(buckets, "cash", "Cash accounts", account)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String key(Enum<?> category)
    {
        return category.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    private static void addCurrency(Map<String, Bucket> buckets, InvestmentVehicle vehicle)
    {
        String code = vehicle.getCurrencyCode();
        if (code != null && !code.isBlank())
            add(buckets, code, code, vehicle);
    }

    private static void add(Map<String, Bucket> buckets, String key, String name, InvestmentVehicle vehicle)
    {
        buckets.computeIfAbsent(key, ignored -> new Bucket(name, new ArrayList<>())).vehicles().add(vehicle);
    }

    private record Bucket(String name, List<InvestmentVehicle> vehicles) {}
}
