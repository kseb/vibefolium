package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import name.abuchen.portfolio.headless.ApiDtos.CandidateExclusion;
import name.abuchen.portfolio.headless.ApiDtos.CandidatePolicy;
import name.abuchen.portfolio.headless.ApiDtos.CandidateUniverseSummary;
import name.abuchen.portfolio.headless.ApiDtos.MissingEligibleInstrument;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.InvestmentVehicle;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.snapshot.ClientSnapshot;

/** Filters the existing purchase universe before any exposure matrices or QP variables are built. */
final class NewMoneyCandidateUniverse
{
    private final CandidatePolicy policy;
    private final List<InvestmentVehicle> vehicles;
    private final CandidateUniverseSummary summary;

    NewMoneyCandidateUniverse(Client client, ClientSnapshot snapshot, List<Taxonomy> taxonomies,
                    List<InvestmentVehicle> existingCandidates, CandidatePolicy policy)
    {
        this.policy = policy;
        var classifier = new InvestmentVehicleClassifier(client);
        var evaluated = new LinkedHashSet<InvestmentVehicle>(client.getSecurities());
        evaluated.addAll(existingCandidates); // Accounts remain eligible only in ALL_SECURITIES, as before.
        var eligible = new ArrayList<InvestmentVehicle>();
        var exclusions = new ArrayList<CandidateExclusion>();
        Map<String, Long> counts = new TreeMap<>();
        for (var vehicle : evaluated.stream().sorted(Comparator.comparing(InvestmentVehicle::getUUID,
                        Comparator.nullsFirst(Comparator.naturalOrder()))).toList())
        {
            var type = vehicle instanceof Security security ? classifier.classify(security) : InvestmentVehicleClassifier.Type.OTHER;
            String reason = null;
            if (!existingCandidates.contains(vehicle))
            {
                var position = snapshot.getPositionsByVehicle().get(vehicle);
                boolean held = position != null && position.getPosition().getShares() > 0;
                boolean optedIn = taxonomies.stream().anyMatch(t -> Boolean.TRUE.equals(t.getRoot().getData("rebalancing-included:" + vehicle.getUUID())));
                if (vehicle instanceof Security security && security.isRetired()) reason = "RETIRED_SECURITY";
                else if (!held && !optedIn) reason = "CLOSED_HISTORICAL_SECURITY";
                else if (taxonomies.stream().anyMatch(t -> !t.isUsedForRebalancing(vehicle))) reason = "REBALANCING_EXCLUDED";
                else reason = "NO_USABLE_EXPOSURE";
            }
            else if (!allows(policy, type))
                reason = type == InvestmentVehicleClassifier.Type.OTHER_ETF ? "UNKNOWN_ETF_NOT_CONFIDENTLY_BROAD" : type.name();
            if (reason == null) eligible.add(vehicle);
            else
            {
                counts.merge(reason, 1L, Long::sum);
                exclusions.add(new CandidateExclusion(vehicle.getUUID(), vehicle.getName(), type.name(), reason));
            }
        }
        vehicles = List.copyOf(eligible);
        summary = new CandidateUniverseSummary(policy, evaluated.size(), vehicles.size(),
                        java.util.Collections.unmodifiableMap(counts), List.copyOf(exclusions));
    }

    static boolean allows(CandidatePolicy policy, InvestmentVehicleClassifier.Type type)
    {
        return policy == CandidatePolicy.ALL_SECURITIES || switch (type)
        {
            case BROAD_MARKET_ETF, REGIONAL_BROAD_ETF, COUNTRY_BROAD_ETF -> true;
            case SECTOR_ETF, THEMATIC_ETF, OTHER_ETF -> policy == CandidatePolicy.ETFS;
            default -> false;
        };
    }

    List<InvestmentVehicle> vehicles() { return vehicles; }
    CandidateUniverseSummary summary() { return summary; }

    /** Important = at least 1 percentage point of current assets and more than one cent.
     * Missing = no eligible purchase has positive exposure AND a marginal reduction
     * in this node's relative deficit, using PP's actual/target effects. This is a
     * coverage diagnostic, not an extra constraint or a claim of joint reachability.
     */
    List<MissingEligibleInstrument> missing(Taxonomy taxonomy, TaxonomyAllocation allocation, long current)
    {
        if (current <= 0) return List.of();
        var effects = allocation.purchaseEffects(vehicles);
        var missing = new ArrayList<MissingEligibleInstrument>();
        int row = 0;
        for (var node : allocation.nodes.values())
        {
            double deficit = (double) node.target.getAmount() - node.actual.getAmount();
            if (node.parentId != null && deficit > 1 && deficit / current >= .01)
            {
                boolean useful = false;
                for (int i = 0; i < vehicles.size(); i++)
                    if (effects.exposure()[row][i] > 0 && effects.deviation()[row][i] + deficit / current > 1e-12)
                        useful = true;
                if (!useful)
                {
                    String type = java.util.Arrays.stream(AutomaticTaxonomy.values()).filter(t -> t.externalId().equals(taxonomy.getId()))
                                    .map(Enum::name).findFirst().orElse(taxonomy.getName());
                    String vehicle = switch (policy) { case BROAD_ETFS -> "broad ETF"; case ETFS -> "ETF"; case ALL_SECURITIES -> "instrument"; };
                    missing.add(new MissingEligibleInstrument(type, taxonomy.getId(), node.classification.getId(), node.classification.getName(),
                                    BigDecimal.valueOf((double) node.target.getAmount() / current),
                                    BigDecimal.valueOf((double) node.actual.getAmount() / current),
                                    "No eligible " + vehicle + " provides sufficient exposure to reduce this target deficit"));
                }
            }
            row++;
        }
        return List.copyOf(missing);
    }
}
