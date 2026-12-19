package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import name.abuchen.portfolio.headless.ApiDtos.RebalanceAdjustment;
import name.abuchen.portfolio.headless.ApiDtos.RebalanceCompatibility;
import name.abuchen.portfolio.headless.ApiDtos.RebalancePreview;
import name.abuchen.portfolio.headless.ApiDtos.RebalancePreviewRequest;
import name.abuchen.portfolio.headless.ApiDtos.RebalanceSolverStatus;
import name.abuchen.portfolio.headless.ApiDtos.ClassificationContribution;
import name.abuchen.portfolio.headless.ApiDtos.ClassificationDetail;
import name.abuchen.portfolio.headless.ApiDtos.TaxonomyDetail;
import name.abuchen.portfolio.headless.ApiDtos.TaxonomyInfo;
import name.abuchen.portfolio.headless.ApiDtos.TaxonomyNode;
import name.abuchen.portfolio.headless.TaxonomyAllocation.Contribution;
import name.abuchen.portfolio.headless.TaxonomyAllocation.Node;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.Classification.Assignment;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.InvestmentVehicle;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.money.CurrencyConverter;
import name.abuchen.portfolio.money.CurrencyConverterImpl;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.snapshot.AssetPosition;
import name.abuchen.portfolio.snapshot.ClientSnapshot;

final class TaxonomyService
{
    private final Client client;
    private final ExchangeRateProviderFactory exchangeRateProviderFactory;
    private final boolean includeDerived;

    TaxonomyService(Client client, ExchangeRateProviderFactory exchangeRateProviderFactory)
    {
        this(client, exchangeRateProviderFactory, false);
    }

    TaxonomyService(Client client, ExchangeRateProviderFactory exchangeRateProviderFactory, boolean includeDerived)
    {
        this.client = client;
        this.exchangeRateProviderFactory = exchangeRateProviderFactory;
        this.includeDerived = includeDerived;
    }

    List<TaxonomyInfo> getTaxonomies()
    {
        var result = new ArrayList<>(client.getTaxonomies().stream().map(taxonomy -> info(taxonomy, false)).toList());
        if (includeDerived)
            for (var view : DerivedTaxonomy.values())
                if (derivedView(view.id) != null)
                    result.add(info(view.create(client), true));
        return List.copyOf(result);
    }

    DerivedTaxonomy derivedView(String taxonomyId)
    {
        if (includeDerived && client.getTaxonomies().stream().noneMatch(taxonomy -> taxonomy.getId().equals(taxonomyId)))
            for (var view : DerivedTaxonomy.values())
                if (view.id.equals(taxonomyId))
                    return view;
        return null;
    }

    TaxonomyDetail getTaxonomy(String taxonomyId)
    {
        Taxonomy taxonomy = findTaxonomy(taxonomyId);
        Calculation calculation = calculate(taxonomy, LocalDate.now());
        return calculation.detail();
    }

    ClassificationDetail getClassification(String taxonomyId, String classificationId)
    {
        Taxonomy taxonomy = findTaxonomy(taxonomyId);
        Calculation calculation = calculate(taxonomy, LocalDate.now());
        return calculation.classification(classificationId);
    }

    TaxonomyDetail getTaxonomy(String taxonomyId, LocalDate date)
    {
        return calculate(findTaxonomy(taxonomyId), date).detail();
    }

    ClassificationDetail getClassification(String taxonomyId, String classificationId, LocalDate date)
    {
        return calculate(findTaxonomy(taxonomyId), date).classification(classificationId);
    }

    RebalancePreview rebalancePreview(String taxonomyId, RebalancePreviewRequest request)
    {
        if (derivedView(taxonomyId) != null)
            throw new IllegalArgumentException("Rebalancing requires a taxonomy with target weights"); //$NON-NLS-1$
        Taxonomy taxonomy = findTaxonomy(taxonomyId);
        if (request == null || request.amount() == null || request.amount().amount() == null)
            throw new IllegalArgumentException("An investment amount is required"); //$NON-NLS-1$
        if (!client.getBaseCurrency().equals(request.amount().currency()))
            throw new IllegalArgumentException("Investment currency must equal workspace currency " + client.getBaseCurrency()); //$NON-NLS-1$
        Money amount;
        try
        {
            amount = Money.of(client.getBaseCurrency(),
                            request.amount().amount().movePointRight(Values.Amount.precision()).longValueExact());
        }
        catch (ArithmeticException exception)
        {
            throw new IllegalArgumentException("Investment amount must fit PP money precision and range", exception); //$NON-NLS-1$
        }
        if (request.mode() == ApiDtos.RebalanceMode.INVEST_NEW_MONEY && amount.getAmount() <= 0)
            throw new IllegalArgumentException("New investment amount must be positive");
        if (request.mode() == ApiDtos.RebalanceMode.INVEST_NEW_MONEY && request.taxonomies() != null)
            return multiTaxonomyPreview(request, amount);
        return calculate(taxonomy, LocalDate.now()).preview(amount, request.mode(), request.candidatePolicy());
    }

    private RebalancePreview multiTaxonomyPreview(RebalancePreviewRequest request, Money amount)
    {
        var seen = java.util.EnumSet.noneOf(AutomaticTaxonomy.class);
        for (var selection : request.taxonomies())
            if (selection == null || !seen.add(selection.taxonomy()))
                throw new IllegalArgumentException("Each taxonomy may be selected only once");
        CurrencyConverter converter = new CurrencyConverterImpl(exchangeRateProviderFactory, client.getBaseCurrency());
        ClientSnapshot snapshot = ClientSnapshot.create(client, converter, LocalDate.now());
        var selected = new ArrayList<MultiTaxonomyNewMoneyAllocation.Selected>();
        var valuationWarnings = new java.util.LinkedHashSet<String>();
        // Fixed display/row order is independent of JSON ordering and translated names.
        for (AutomaticTaxonomy type : List.of(AutomaticTaxonomy.REGION, AutomaticTaxonomy.SECTOR,
                        AutomaticTaxonomy.ASSET_CLASS, AutomaticTaxonomy.COUNTRY))
        {
            var selection = request.taxonomies().stream().filter(s -> s.enabled() && s.taxonomy() == type).findFirst();
            if (selection.isEmpty()) continue;
            var taxonomy = client.getTaxonomies().stream().filter(t -> type.externalId().equals(t.getId())
                            && AutomaticTaxonomy.SOURCE.equals(t.getSource())).findFirst().orElse(null);
            if (taxonomy == null)
            {
                selected.add(new MultiTaxonomyNewMoneyAllocation.Selected(selection.get(), null, null, "Managed taxonomy is unavailable"));
                continue;
            }
            try
            {
                var calculation = new Calculation(taxonomy, snapshot);
                valuationWarnings.addAll(calculation.warnings.stream().filter(w -> !calculation.allocation.warnings.contains(w)).toList());
                selected.add(new MultiTaxonomyNewMoneyAllocation.Selected(selection.get(), taxonomy, calculation.allocation, null));
            }
            catch (IllegalArgumentException e)
            {
                selected.add(new MultiTaxonomyNewMoneyAllocation.Selected(selection.get(), taxonomy, null, e.getMessage()));
            }
        }
        return new MultiTaxonomyNewMoneyAllocation(client, snapshot, selected, List.copyOf(valuationWarnings), request.candidatePolicy()).preview(amount);
    }

    private Calculation calculate(Taxonomy taxonomy, LocalDate date)
    {
        CurrencyConverter converter = new CurrencyConverterImpl(exchangeRateProviderFactory, client.getBaseCurrency());
        ClientSnapshot snapshot = ClientSnapshot.create(client, converter, date);
        return new Calculation(taxonomy, snapshot);
    }

    private Taxonomy findTaxonomy(String id)
    {
        DerivedTaxonomy view = derivedView(id);
        if (view != null)
            return view.create(client);
        return client.getTaxonomies().stream().filter(taxonomy -> taxonomy.getId().equals(id)).findFirst()
                        .orElseThrow(() -> new ResourceNotFoundException("Taxonomy not found: " + id)); //$NON-NLS-1$
    }

    private static TaxonomyInfo info(Taxonomy taxonomy, boolean derived)
    {
        var classifications = taxonomy.getAllClassifications();
        boolean hasAssignments = classifications.stream().anyMatch(c -> !c.getAssignments().isEmpty());
        Classification root = taxonomy.getRoot();
        return new TaxonomyInfo(taxonomy.getId(), taxonomy.getName(), root.getId(), root.getName(),
                        classifications.size(), hasAssignments, derived, derived);
    }

    private static BigDecimal ratio(long value, long total)
    {
        return total == 0 ? null : BigDecimal.valueOf((double) value / (double) total);
    }

    private static BigDecimal weight(int value)
    {
        return BigDecimal.valueOf(value / (double) Classification.ONE_HUNDRED_PERCENT);
    }

    private static String color(String value)
    {
        return value != null && value.matches("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?") ? value : null; //$NON-NLS-1$
    }

    private final class Calculation
    {
        private final Taxonomy taxonomy;
        private final ClientSnapshot snapshot;
        private final LocalDate date;
        private final Map<InvestmentVehicle, AssetPosition> positions;
        private final TaxonomyAllocation allocation;
        private final Money total;
        private final Money unassigned;
        private final Money classified;
        private final Node root;
        private final List<String> warnings = new ArrayList<>();

        private Calculation(Taxonomy taxonomy, ClientSnapshot snapshot)
        {
            this.taxonomy = taxonomy;
            this.snapshot = snapshot;
            this.date = snapshot.getTime();
            this.positions = snapshot.getPositionsByVehicle();
            this.allocation = new TaxonomyAllocation(client, taxonomy, snapshot, derivedView(taxonomy.getId()) == null);
            this.total = snapshot.getMonetaryAssets();
            this.unassigned = allocation.unassignedValue;
            this.root = allocation.root;
            this.classified = root.actual;
            warnings.addAll(allocation.warnings);
            collectWarnings();
        }

        private TaxonomyDetail detail()
        {
            return new TaxonomyDetail(info(taxonomy, root.target == null), date, PortfolioService.moneyValue(total),
                            PortfolioService.moneyValue(classified), PortfolioService.moneyValue(unassigned), dto(root),
                            List.copyOf(warnings), null);
        }

        private RebalancePreview preview(Money amount, ApiDtos.RebalanceMode mode, ApiDtos.CandidatePolicy policy)
        {
            if (mode == ApiDtos.RebalanceMode.INVEST_NEW_MONEY)
                return new NewMoneyAllocation(client, taxonomy, snapshot, allocation, warnings, policy).preview(amount);
            var solution = new TaxonomyRebalancing(taxonomy).solve(allocation, amount);
            var vehicles = solution.getInvestmentVehicles().stream()
                            .sorted(Comparator.comparing(InvestmentVehicle::getName, String.CASE_INSENSITIVE_ORDER)
                                            .thenComparing(InvestmentVehicle::getUUID)).toList();
            List<RebalanceAdjustment> adjustments = new ArrayList<>();
            Money positive = Money.of(client.getBaseCurrency(), 0);
            Money negative = positive;
            boolean ambiguous = false;
            boolean inexact = false;
            for (InvestmentVehicle vehicle : vehicles)
            {
                Money value = solution.getMoney(vehicle);
                if (value.getAmount() >= 0) positive = positive.add(value);
                else negative = negative.add(value);
                ambiguous |= solution.isAmbigous(vehicle);
                inexact |= !solution.isExact(vehicle);
                adjustments.add(new RebalanceAdjustment(vehicle.getUUID(), vehicle instanceof Account ? "ACCOUNT" : "SECURITY", //$NON-NLS-1$ //$NON-NLS-2$
                                vehicle.getName(), PortfolioService.moneyValue(value), solution.isExact(vehicle),
                                solution.isAmbigous(vehicle)));
            }
            Money net = positive.add(negative);
            Money residual = amount.subtract(net);
            RebalanceSolverStatus status = adjustments.isEmpty() ? RebalanceSolverStatus.NO_ADJUSTMENTS
                            : inexact ? (ambiguous ? RebalanceSolverStatus.INEXACT_AMBIGUOUS : RebalanceSolverStatus.INEXACT)
                                            : ambiguous ? RebalanceSolverStatus.AMBIGUOUS : RebalanceSolverStatus.EXACT;
            return new RebalancePreview(taxonomy.getId(), taxonomy.getName(), date,
                            PortfolioService.moneyValue(amount), PortfolioService.moneyValue(total),
                            PortfolioService.moneyValue(classified), PortfolioService.moneyValue(unassigned), status,
                            List.copyOf(adjustments), PortfolioService.moneyValue(positive), PortfolioService.moneyValue(negative),
                            PortfolioService.moneyValue(net), PortfolioService.moneyValue(residual), !negative.isZero(), ambiguous,
                            inexact, negative.isZero() ? RebalanceCompatibility.BUY_ONLY_COMPATIBLE
                                            : RebalanceCompatibility.REQUIRES_REDUCTIONS, List.copyOf(warnings),
                            ApiDtos.RebalanceMode.FULL_REBALANCE, null);
        }

        private ClassificationDetail classification(String id)
        {
            if (Classification.UNASSIGNED_ID.equals(id))
                return new ClassificationDetail(id, "Without classification", null, true,
                                PortfolioService.moneyValue(unassigned), ratio(unassigned.getAmount(), total.getAmount()),
                                root.target == null ? null : BigDecimal.ZERO, unassignedContributions());

            Node node = allocation.nodes.get(id);
            if (node == null)
                throw new ResourceNotFoundException("Classification not found: " + id); //$NON-NLS-1$

            return new ClassificationDetail(node.classification.getId(), node.classification.getName(), node.parentId,
                            false, PortfolioService.moneyValue(node.actual), ratio(node.actual.getAmount(), total.getAmount()),
                            node.target == null ? null : ratio(node.target.getAmount(), total.getAmount()), contributions(node));
        }

        private TaxonomyNode dto(Node node)
        {
            long totalAmount = total.getAmount();
            Money deviation = node.target == null ? null : node.actual.subtract(node.target);
            return new TaxonomyNode(node.classification.getId(), node.classification.getName(), node.parentId,
                            node.target == null ? null : weight(node.classification.getWeight()),
                            PortfolioService.moneyValue(node.actual), ratio(node.actual.getAmount(), totalAmount),
                            node.target == null ? null : PortfolioService.moneyValue(node.target),
                            node.target == null ? null : ratio(node.target.getAmount(), totalAmount),
                            deviation == null ? null : ratio(deviation.getAmount(), totalAmount),
                            deviation == null ? null : PortfolioService.moneyValue(deviation),
                            color(node.classification.getColor()), !node.classification.getAssignments().isEmpty(),
                            node.children.stream().map(this::dto).toList());
        }

        private List<ClassificationContribution> contributions(Node requested)
        {
            List<ClassificationContribution> answer = new ArrayList<>();
            collectContributions(requested, requested, answer);
            return List.copyOf(answer);
        }

        private void collectContributions(Node requested, Node current, List<ClassificationContribution> answer)
        {
            for (Contribution contribution : current.assignments)
            {
                if (!contribution.actual().isZero())
                    answer.add(mapContribution(contribution.assignment(), current.classification,
                                    current != requested, contribution.actual()));
            }
            current.children.forEach(child -> collectContributions(requested, child, answer));
        }

        private List<ClassificationContribution> unassignedContributions()
        {
            return allocation.unassigned.stream().filter(c -> !c.actual().isZero())
                            .map(c -> mapContribution(c.assignment(), null, false, c.actual())).toList();
        }

        private ClassificationContribution mapContribution(Assignment assignment, Classification classification,
                        boolean nested, Money value)
        {
            InvestmentVehicle vehicle = assignment.getInvestmentVehicle();
            String type = vehicle instanceof Account ? "ACCOUNT" : vehicle instanceof Security ? "SECURITY" : "OTHER"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            return new ClassificationContribution(vehicle.getUUID(), type, vehicle.getName(),
                            classification != null ? classification.getId() : Classification.UNASSIGNED_ID,
                            classification != null ? classification.getName() : "Without classification", nested,
                            weight(assignment.getWeight()), PortfolioService.moneyValue(value));
        }

        private void collectWarnings()
        {
            for (AssetPosition position : positions.values())
            {
                if (position.getSecurity() != null && position.getPosition().getShares() != 0
                                && position.getPosition().getPrice().getValue() == 0)
                    warnings.add(missingPriceDiagnostic(position)); //$NON-NLS-1$

                Money rawValue = position.getPosition().calculateValue();
                if (!canConvert(rawValue))
                    warnings.add("Missing currency conversion from " + rawValue.getCurrencyCode() + " to " //$NON-NLS-1$ //$NON-NLS-2$
                                    + client.getBaseCurrency());
            }
        }

        private String missingPriceDiagnostic(AssetPosition position)
        {
            String shares = BigDecimal.valueOf(position.getPosition().getShares(), Values.Share.precision())
                            .stripTrailingZeros().toPlainString();
            String message = "Missing current price for " + position.getDescription() + ": calculated holding is " + shares + " units.";
            var sales = client.getPortfolios().stream().flatMap(p -> p.getTransactions().stream())
                            .filter(t -> t.getSecurity() == position.getSecurity() && t.getType() == PortfolioTransaction.Type.SELL
                                            && !t.getDateTime().toLocalDate().isAfter(date)).toList();
            var latest = sales.stream().map(PortfolioTransaction::getDateTime).max(java.time.LocalDateTime::compareTo);
            if (latest.isPresent() && sales.stream().filter(t -> t.getDateTime().equals(latest.get())).allMatch(t -> t.getShares() == 0))
                message += " Latest SELL on " + latest.get().toLocalDate() + " has zero shares. Check the source transaction quantity.";
            return message;
        }

        private boolean canConvert(Money value)
        {
            if (value.isZero() || client.getBaseCurrency().equals(value.getCurrencyCode()))
                return true;
            var series = exchangeRateProviderFactory.getTimeSeries(value.getCurrencyCode(), client.getBaseCurrency());
            return (series.getProvider().isPresent() || !series.getComposition().isEmpty())
                            && series.lookupRate(date).isPresent();
        }
    }

}
