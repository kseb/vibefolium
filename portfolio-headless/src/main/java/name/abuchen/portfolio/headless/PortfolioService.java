package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import name.abuchen.portfolio.headless.ApiDtos.AccountInfo;
import name.abuchen.portfolio.headless.ApiDtos.AnnualReturn;
import name.abuchen.portfolio.headless.ApiDtos.ClassificationDetail;
import name.abuchen.portfolio.headless.ApiDtos.ClientInfo;
import name.abuchen.portfolio.headless.ApiDtos.Holding;
import name.abuchen.portfolio.headless.ApiDtos.MoneyValue;
import name.abuchen.portfolio.headless.ApiDtos.Overview;
import name.abuchen.portfolio.headless.ApiDtos.OverviewAccount;
import name.abuchen.portfolio.headless.ApiDtos.OverviewPortfolio;
import name.abuchen.portfolio.headless.ApiDtos.Performance;
import name.abuchen.portfolio.headless.ApiDtos.PerformancePoint;
import name.abuchen.portfolio.headless.ApiDtos.PortfolioInfo;
import name.abuchen.portfolio.headless.ApiDtos.PriceValue;
import name.abuchen.portfolio.headless.ApiDtos.SecurityDetail;
import name.abuchen.portfolio.headless.ApiDtos.SecurityHolding;
import name.abuchen.portfolio.headless.ApiDtos.SecurityInfo;
import name.abuchen.portfolio.headless.ApiDtos.SecurityPerformanceSummary;
import name.abuchen.portfolio.headless.ApiDtos.SecurityTransaction;
import name.abuchen.portfolio.headless.ApiDtos.SinceInceptionPerformance;
import name.abuchen.portfolio.headless.ApiDtos.TaxonomyDetail;
import name.abuchen.portfolio.headless.ApiDtos.TaxonomyInfo;
import name.abuchen.portfolio.headless.ApiDtos.TransactionPage;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.CostMethod;
import name.abuchen.portfolio.model.CrossEntry;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransferEntry;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.TaxesAndFees;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.model.TransactionPair;
import name.abuchen.portfolio.money.CurrencyConverter;
import name.abuchen.portfolio.money.CurrencyConverterImpl;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.MoneyCollectors;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.snapshot.AccountSnapshot;
import name.abuchen.portfolio.snapshot.ClientSnapshot;
import name.abuchen.portfolio.snapshot.PortfolioSnapshot;
import name.abuchen.portfolio.snapshot.PerformanceIndex;
import name.abuchen.portfolio.snapshot.SecurityPosition;
import name.abuchen.portfolio.snapshot.security.LazySecurityPerformanceSnapshot;
import name.abuchen.portfolio.util.Interval;

public class PortfolioService
{
    private final Client client;
    private final ExchangeRateProviderFactory exchangeRateProviderFactory;

    PortfolioService(Client client)
    {
        this.client = client;
        this.exchangeRateProviderFactory = new ExchangeRateProviderFactory(client);
    }

    public ClientInfo getClientInfo()
    {
        return new ClientInfo(client.getBaseCurrency(), client.getFileVersionAfterRead(), client.getAccounts().size(),
                        client.getPortfolios().size(), client.getSecurities().size());
    }

    public List<AccountInfo> getAccounts()
    {
        LocalDateTime now = LocalDateTime.now();
        return client.getAccounts().stream()
                        .map(account -> new AccountInfo(account.getUUID(), account.getName(), account.getCurrencyCode(),
                                        BigDecimal.valueOf(account.getCurrentAmount(now), Values.Money.precision())))
                        .toList();
    }

    public List<PortfolioInfo> getPortfolios()
    {
        return client.getPortfolios().stream().map(portfolio -> {
            var referenceAccount = portfolio.getReferenceAccount();
            return new PortfolioInfo(portfolio.getUUID(), portfolio.getName(),
                            referenceAccount != null ? referenceAccount.getUUID() : null,
                            referenceAccount != null ? referenceAccount.getName() : null);
        }).toList();
    }

    public List<SecurityInfo> getSecurities()
    {
        return client.getSecurities().stream()
                        .map(security -> new SecurityInfo(security.getUUID(), security.getName(), security.getIsin(),
                                        security.getWkn(), security.getTickerSymbol(), security.getCurrencyCode()))
                        .toList();
    }

    public List<TaxonomyInfo> getTaxonomies()
    {
        return new TaxonomyService(client, exchangeRateProviderFactory).getTaxonomies();
    }

    public TaxonomyDetail getTaxonomy(String taxonomyId)
    {
        return new TaxonomyService(client, exchangeRateProviderFactory).getTaxonomy(taxonomyId);
    }

    public ClassificationDetail getClassification(String taxonomyId, String classificationId)
    {
        return new TaxonomyService(client, exchangeRateProviderFactory).getClassification(taxonomyId,
                        classificationId);
    }

    public TransactionPage getTransactions(LocalDate from, LocalDate to, String type, String securityId,
                    String accountId, String portfolioId, int page, int size)
    {
        return new TransactionService(client).getTransactions(from, to, type, securityId, accountId, portfolioId,
                        page, size);
    }

    public SecurityDetail getSecurity(String id)
    {
        LocalDate today = LocalDate.now();
        return getSecurity(id, today.minusYears(1), today);
    }

    Interval securityInterval(String id, String period)
    {
        Security security = findSecurity(id);
        LocalDate end = LocalDate.now();
        LocalDate start = switch (period)
        {
            case "1M" -> end.minusMonths(1); //$NON-NLS-1$
            case "3M" -> end.minusMonths(3); //$NON-NLS-1$
            case "6M" -> end.minusMonths(6); //$NON-NLS-1$
            case "YTD" -> end.withDayOfYear(1).minusDays(1); //$NON-NLS-1$
            case "1Y" -> end.minusYears(1); //$NON-NLS-1$
            case "3Y" -> end.minusYears(3); //$NON-NLS-1$
            // PP intervals exclude their start; include the first economic event.
            case "MAX" -> security.getTransactions(client).stream() //$NON-NLS-1$
                            .map(pair -> pair.getTransaction().getDateTime().toLocalDate())
                            .filter(date -> !date.isAfter(end)).min(LocalDate::compareTo)
                            .map(date -> date.minusDays(1)).orElse(end.minusYears(1));
            default -> throw new IllegalArgumentException("Unsupported security period: " + period); //$NON-NLS-1$
        };
        return Interval.of(start, end);
    }

    SecurityDetail getSecurity(String id, LocalDate from, LocalDate to)
    {
        Security security = findSecurity(id);
        LocalDate date = LocalDate.now();
        CurrencyConverter converter = new CurrencyConverterImpl(exchangeRateProviderFactory, client.getBaseCurrency());

        List<SecurityHolding> holdings = client.getPortfolios().stream().map(portfolio -> {
            var position = PortfolioSnapshot.create(portfolio, converter, date).getPositionsBySecurity().get(security);
            return position != null ? mapSecurityHolding(portfolio, position, converter, date) : null;
        }).filter(java.util.Objects::nonNull).toList();

        var jointPosition = ClientSnapshot.create(client, converter, date).getJointPortfolio().getPositionsBySecurity()
                        .get(security);
        long shares = jointPosition != null ? jointPosition.getShares() : 0;
        Money marketValue = jointPosition != null ? jointPosition.calculateValue()
                        : Money.of(security.getCurrencyCode(), 0);

        var latest = security.getSecurityPrice(date);
        boolean hasLatestPrice = latest.getValue() != 0;
        String latestFeed = security.getLatestFeed() != null ? security.getLatestFeed() : security.getFeed();

        return new SecurityDetail(security.getUUID(), security.getName(), security.getIsin(), security.getWkn(),
                        security.getTickerSymbol(), security.getCurrencyCode(), security.getNote(), security.getFeed(),
                        latestFeed, security.getCalendar(), security.isRetired(), client.getBaseCurrency(),
                        hasLatestPrice ? priceValue(latest.getValue(), security.getCurrencyCode()) : null,
                        hasLatestPrice ? latest.getDate() : null,
                        BigDecimal.valueOf(shares, Values.Share.precision()), moneyValue(marketValue),
                        convertedMoneyValue(marketValue, converter, date), holdings,
                        getSecurityPerformance(security, converter, from, to), securityPriceHistory(security, from, to));
    }

    private List<ApiDtos.SecurityPricePoint> securityPriceHistory(Security security, LocalDate from, LocalDate to)
    {
        var prices = new java.util.TreeMap<LocalDate, ApiDtos.SecurityPricePoint>();
        for (var price : security.getPricesIncludingLatest())
        {
            if (!price.getDate().isBefore(from) && !price.getDate().isAfter(to) && price.getValue() != 0)
                prices.put(price.getDate(), new ApiDtos.SecurityPricePoint(price.getDate(),
                                priceValue(price.getValue(), security.getCurrencyCode())));
        }
        return List.copyOf(prices.values());
    }

    public List<SecurityTransaction> getSecurityTransactions(String id, LocalDate from, LocalDate to)
    {
        Security security = findSecurity(id);
        if (from != null && to != null && from.isAfter(to))
            throw new IllegalArgumentException("Query parameter 'from' must not be after 'to'"); //$NON-NLS-1$

        Set<CrossEntry> seenCrossEntries = Collections.newSetFromMap(new IdentityHashMap<>());
        List<SecurityTransaction> transactions = new ArrayList<>();

        for (TransactionPair<?> pair : security.getTransactions(client))
        {
            Transaction transaction = pair.getTransaction();
            LocalDate date = transaction.getDateTime().toLocalDate();
            if ((from != null && date.isBefore(from)) || (to != null && date.isAfter(to)))
                continue;

            CrossEntry crossEntry = transaction.getCrossEntry();
            if (crossEntry != null && !seenCrossEntries.add(crossEntry))
                continue;

            if (crossEntry instanceof PortfolioTransferEntry transfer)
                transactions.add(mapSecurityTransaction(new TransactionPair<>(transfer.getSourcePortfolio(),
                                transfer.getSourceTransaction()), "TRANSFER", transfer.getTargetPortfolio())); //$NON-NLS-1$
            else
                transactions.add(mapSecurityTransaction(pair, transactionType(transaction), null));
        }

        transactions.sort(Comparator.comparing(SecurityTransaction::dateTime));
        return List.copyOf(transactions);
    }

    public Overview getOverview()
    {
        return getOverview(LocalDate.now());
    }

    Overview getOverview(LocalDate date)
    {
        return getOverview(date, true);
    }

    Overview getOverview(LocalDate date, boolean includeHoldings)
    {
        CurrencyConverter converter = new CurrencyConverterImpl(exchangeRateProviderFactory, client.getBaseCurrency());
        ClientSnapshot snapshot = ClientSnapshot.create(client, converter, date);

        List<OverviewAccount> accounts = snapshot.getAccounts().stream()
                        .map(account -> mapAccount(account, converter, date)).toList();
        List<OverviewPortfolio> portfolios = snapshot.getPortfolios().stream()
                        .map(portfolio -> mapPortfolio(portfolio, date)).toList();
        List<Holding> holdings = includeHoldings ? snapshot.getJointPortfolio().getPositions().stream()
                        .map(position -> mapHolding(position, converter, date)).toList() : List.of();

        boolean cashConvertible = snapshot.getAccounts().stream()
                        .allMatch(account -> canConvert(account.getUnconvertedFunds(), date));
        boolean securitiesConvertible = snapshot.getJointPortfolio().getPositions().stream()
                        .allMatch(position -> canConvert(position.calculateValue(), date));

        MoneyValue cashValue = null;
        if (cashConvertible)
        {
            Money cash = snapshot.getAccounts().stream().map(AccountSnapshot::getFunds)
                            .collect(MoneyCollectors.sum(client.getBaseCurrency()));
            cashValue = moneyValue(cash);
        }

        MoneyValue securitiesValue = securitiesConvertible ? moneyValue(snapshot.getJointPortfolio().getValue()) : null;
        MoneyValue totalValue = cashConvertible && securitiesConvertible ? moneyValue(snapshot.getMonetaryAssets()) : null;

        return new Overview(date, client.getBaseCurrency(), totalValue, cashValue, securitiesValue, accounts, portfolios,
                        holdings, null, null);
    }

    ApiDtos.SecurityTablePage<Holding> holdings(LocalDate date, SecurityTableQuery query)
    {
        var converter = new CurrencyConverterImpl(exchangeRateProviderFactory, client.getBaseCurrency());
        var positions = ClientSnapshot.create(client, converter, date).getJointPortfolio().getPositions().stream()
                        .filter(position -> query.matches(position.getSecurity()))
                        .sorted(Comparator.comparing(SecurityPosition::getSecurity, query.order())).toList();
        var rows = positions.stream().skip(query.offset()).limit(query.size())
                        .map(position -> mapHolding(position, converter, date)).toList();
        return query.result(rows, positions.size());
    }

    public Performance getPerformance(LocalDate from, LocalDate to)
    {
        return calculatePerformance(from, to, true).performance();
    }

    record PerformanceCalculation(Performance performance, PerformanceIndex index) {}

    PerformanceCalculation calculatePerformance(LocalDate from, LocalDate to, boolean includeHistory)
    {
        LocalDate today = LocalDate.now();
        LocalDate end = to != null ? to : today;
        LocalDate start = from != null ? from : end.minusYears(1);

        if (!start.isBefore(end))
            throw new IllegalArgumentException("Query parameter 'from' must be before 'to'"); //$NON-NLS-1$
        if (end.isAfter(today))
            throw new IllegalArgumentException("Query parameter 'to' must not be in the future"); //$NON-NLS-1$

        CurrencyConverter converter = new CurrencyConverterImpl(exchangeRateProviderFactory, client.getBaseCurrency());
        List<Exception> calculationWarnings = new ArrayList<>();
        PerformanceIndex index = PerformanceIndex.forClient(client, converter, Interval.of(start, end),
                        calculationWarnings);

        boolean hasData = index.getFirstDataPoint().isPresent();
        LocalDate availableFrom = client.getAllTransactions().stream()
                        .map(pair -> pair.getTransaction().getDateTime().toLocalDate()).min(LocalDate::compareTo)
                        .orElse(null);
        var annualAnalysis = includeHistory ? annualPerformance(availableFrom, end, converter)
                        : new AnnualAnalysis(List.of(), null);

        if (!hasData)
            return new PerformanceCalculation(new Performance(start, end, availableFrom, client.getBaseCurrency(), null, null, null, null, null,
                            false, List.of(), calculationWarnings.stream().map(Exception::getMessage).toList(),
                            annualAnalysis.rows(), annualAnalysis.sinceInception()), index);

        LocalDate[] dates = index.getDates();
        long[] totals = index.getTotals();
        double[] accumulated = index.getAccumulatedPercentage();
        List<PerformancePoint> timeSeries = new ArrayList<>(dates.length);

        for (int ii = 0; ii < dates.length; ii++)
        {
            timeSeries.add(new PerformancePoint(dates[ii],
                            moneyValue(Money.of(client.getBaseCurrency(), totals[ii])), percentage(accumulated[ii])));
        }

        var performanceSnapshot = index.getClientPerformanceSnapshot().orElseThrow();
        return new PerformanceCalculation(new Performance(start, end, availableFrom, client.getBaseCurrency(),
                        moneyValue(Money.of(client.getBaseCurrency(), totals[0])),
                        moneyValue(Money.of(client.getBaseCurrency(), totals[totals.length - 1])),
                        moneyValue(performanceSnapshot.getAbsoluteDelta()), percentage(index.getFinalAccumulatedPercentage()),
                        percentageOrNull(performanceSnapshot.getPerformanceIRR()), true, List.copyOf(timeSeries),
                        calculationWarnings.stream().map(Exception::getMessage).toList(), annualAnalysis.rows(),
                        annualAnalysis.sinceInception()), index);
    }

    ApiDtos.PerformanceHistory getPerformanceHistory(LocalDate to)
    {
        LocalDate end = to != null ? to : LocalDate.now();
        if (end.isAfter(LocalDate.now()))
            throw new IllegalArgumentException("Query parameter 'to' must not be in the future"); //$NON-NLS-1$
        LocalDate availableFrom = client.getAllTransactions().stream()
                        .map(pair -> pair.getTransaction().getDateTime().toLocalDate()).min(LocalDate::compareTo)
                        .orElse(null);
        var converter = new CurrencyConverterImpl(exchangeRateProviderFactory, client.getBaseCurrency());
        var history = annualPerformance(availableFrom, end, converter);
        return new ApiDtos.PerformanceHistory(end, availableFrom, history.rows(), history.sinceInception(), null);
    }

    private AnnualAnalysis annualPerformance(LocalDate availableFrom, LocalDate end, CurrencyConverter converter)
    {
        if (availableFrom == null || availableFrom.isAfter(end))
            return new AnnualAnalysis(List.of(), null);

        LocalDate inceptionReference = availableFrom.minusDays(1);
        List<AnnualReturn> rows = new ArrayList<>();
        for (int year = availableFrom.getYear(); year <= end.getYear(); year++)
        {
            LocalDate includedFrom = year == availableFrom.getYear() ? availableFrom : LocalDate.of(year, 1, 1);
            LocalDate lastDay = LocalDate.of(year, 12, 31);
            LocalDate rowEnd = lastDay.isBefore(end) ? lastDay : end;
            LocalDate referenceDate = includedFrom.minusDays(1);
            List<Exception> warnings = new ArrayList<>();
            PerformanceIndex index = PerformanceIndex.forClient(client, converter,
                            Interval.of(referenceDate, rowEnd), warnings);

            long deposits = sum(index.getInboundTransferals(), 1);
            long withdrawals = sum(index.getOutboundTransferals(), 1);
            long[] totals = index.getTotals();
            var snapshot = index.getClientPerformanceSnapshot().orElseThrow();
            BigDecimal irr = meaningfulIrr(totals[0], totals[totals.length - 1], deposits, withdrawals,
                            snapshot.getPerformanceIRR());
            boolean partial = !includedFrom.equals(LocalDate.of(year, 1, 1)) || !rowEnd.equals(lastDay);
            boolean ytd = year == LocalDate.now().getYear() && rowEnd.isBefore(lastDay);

            rows.add(new AnnualReturn(year, referenceDate, includedFrom, rowEnd, partial, ytd,
                            money(totals[0]), money(totals[totals.length - 1]), money(deposits), money(withdrawals),
                            money(deposits - withdrawals), moneyValue(snapshot.getAbsoluteDelta()),
                            percentage(index.getFinalAccumulatedPercentage()), irr,
                            warnings.stream().map(Exception::getMessage).toList()));
        }

        List<Exception> inceptionWarnings = new ArrayList<>();
        PerformanceIndex inception = PerformanceIndex.forClient(client, converter,
                        Interval.of(inceptionReference, end), inceptionWarnings);
        long[] totals = inception.getTotals();
        long deposits = sum(inception.getInboundTransferals(), 1);
        long withdrawals = sum(inception.getOutboundTransferals(), 1);
        var snapshot = inception.getClientPerformanceSnapshot().orElseThrow();
        boolean annualizable = inception.getActualInterval().getDays() >= 365;
        var sinceInception = new SinceInceptionPerformance(inceptionReference, availableFrom, end,
                        percentage(inception.getFinalAccumulatedPercentage()),
                        annualizable ? percentageOrNull(inception.getFinalAccumulatedAnnualizedPercentage()) : null,
                        meaningfulIrr(totals[0], totals[totals.length - 1], deposits, withdrawals,
                                        snapshot.getPerformanceIRR()),
                        annualizable);
        return new AnnualAnalysis(List.copyOf(rows), sinceInception);
    }

    private MoneyValue money(long amount)
    {
        return moneyValue(Money.of(client.getBaseCurrency(), amount));
    }

    private static long sum(long[] values, int fromIndex)
    {
        long result = 0;
        for (int ii = fromIndex; ii < values.length; ii++)
            result += values[ii];
        return result;
    }

    private static BigDecimal meaningfulIrr(long startValue, long endValue, long deposits, long withdrawals,
                    double value)
    {
        boolean hasInvestment = startValue != 0 || deposits != 0;
        boolean hasReturn = endValue != 0 || withdrawals != 0;
        return hasInvestment && hasReturn ? percentageOrNull(value) : null;
    }

    private record AnnualAnalysis(List<AnnualReturn> rows, SinceInceptionPerformance sinceInception)
    {
    }

    private Security findSecurity(String id)
    {
        return client.getSecurities().stream().filter(security -> security.getUUID().equals(id)).findFirst()
                        .orElseThrow(() -> new ResourceNotFoundException("Security not found: " + id)); //$NON-NLS-1$
    }

    private SecurityHolding mapSecurityHolding(Portfolio portfolio, SecurityPosition position,
                    CurrencyConverter converter, LocalDate date)
    {
        Money value = position.calculateValue();
        return new SecurityHolding(portfolio.getUUID(), portfolio.getName(),
                        BigDecimal.valueOf(position.getShares(), Values.Share.precision()), moneyValue(value),
                        convertedMoneyValue(value, converter, date));
    }

    private SecurityPerformanceSummary getSecurityPerformance(Security security, CurrencyConverter converter,
                    LocalDate from, LocalDate to)
    {
        var record = LazySecurityPerformanceSnapshot.create(client, converter, Interval.of(from, to))
                        .getRecord(security).orElse(null);
        if (record == null)
            return null;

        return new SecurityPerformanceSummary(from, to, CostMethod.FIFO.name(), moneyValue(record.getMarketValue()),
                        moneyValue(record.getCost(CostMethod.FIFO, TaxesAndFees.INCLUDED)),
                        moneyValue(record.getRealizedCapitalGains(CostMethod.FIFO, TaxesAndFees.INCLUDED)
                                        .getCapitalGains()),
                        moneyValue(record.getUnrealizedCapitalGains(CostMethod.FIFO, TaxesAndFees.INCLUDED)
                                        .getCapitalGains()),
                        moneyValue(record.getSumOfDividends()), moneyValue(record.getFees()), moneyValue(record.getTaxes()),
                        percentageOrNull(record.getIrr()),
                        percentageOrNull(record.getTrueTimeWeightedRateOfReturn()));
    }

    private SecurityTransaction mapSecurityTransaction(TransactionPair<?> pair, String type,
                    Portfolio relatedPortfolio)
    {
        Transaction transaction = pair.getTransaction();
        Portfolio portfolio = pair.getOwner() instanceof Portfolio value ? value : null;
        Account account = pair.getOwner() instanceof Account value ? value : null;

        if (transaction.getCrossEntry() instanceof BuySellEntry entry)
        {
            portfolio = entry.getPortfolio();
            account = entry.getAccount();
        }

        BigDecimal shares = transaction.getShares() != 0
                        ? BigDecimal.valueOf(transaction.getShares(), Values.Share.precision())
                        : null;
        PriceValue price = transaction instanceof PortfolioTransaction portfolioTransaction
                        && portfolioTransaction.getShares() != 0
                                        ? priceValue(portfolioTransaction.getGrossPricePerShare().getAmount(),
                                                        portfolioTransaction.getCurrencyCode())
                                        : null;

        return new SecurityTransaction(transaction.getUUID(), transaction.getDateTime(), type,
                        transaction.getSecurity().getUUID(), transaction.getSecurity().getName(),
                        portfolio != null ? portfolio.getUUID() : null, portfolio != null ? portfolio.getName() : null,
                        relatedPortfolio != null ? relatedPortfolio.getUUID() : null,
                        relatedPortfolio != null ? relatedPortfolio.getName() : null,
                        account != null ? account.getUUID() : null, account != null ? account.getName() : null, shares,
                        price, moneyValue(transaction.getMonetaryAmount()), moneyValue(transaction.getGrossValue()),
                        unitValue(transaction, Transaction.Unit.Type.FEE),
                        unitValue(transaction, Transaction.Unit.Type.TAX), transaction.getNote());
    }

    private static String transactionType(Transaction transaction)
    {
        if (transaction instanceof PortfolioTransaction portfolioTransaction)
            return portfolioTransaction.getType().name();
        if (transaction instanceof AccountTransaction accountTransaction)
            return accountTransaction.getType() == AccountTransaction.Type.DIVIDENDS ? "DIVIDEND" //$NON-NLS-1$
                            : accountTransaction.getType().name();
        throw new IllegalArgumentException("Unsupported transaction type: " + transaction.getClass().getName()); //$NON-NLS-1$
    }

    private static MoneyValue unitValue(Transaction transaction, Transaction.Unit.Type type)
    {
        return transaction.getUnit(type).isPresent() ? moneyValue(transaction.getUnitSum(type)) : null;
    }

    private static PriceValue priceValue(long value, String currency)
    {
        return new PriceValue(BigDecimal.valueOf(value, Values.Quote.precision()), currency);
    }

    private OverviewAccount mapAccount(AccountSnapshot snapshot, CurrencyConverter converter, LocalDate date)
    {
        Money originalValue = snapshot.getUnconvertedFunds();
        return new OverviewAccount(snapshot.getAccount().getUUID(), snapshot.getAccount().getName(),
                        snapshot.getAccount().getCurrencyCode(), moneyValue(originalValue),
                        convertedMoneyValue(originalValue, converter, date));
    }

    private OverviewPortfolio mapPortfolio(PortfolioSnapshot snapshot, LocalDate date)
    {
        var portfolio = snapshot.getPortfolio();
        var referenceAccount = portfolio.getReferenceAccount();
        boolean convertible = snapshot.getPositions().stream().allMatch(p -> canConvert(p.calculateValue(), date));

        return new OverviewPortfolio(portfolio.getUUID(), portfolio.getName(),
                        convertible ? moneyValue(snapshot.getValue()) : null,
                        referenceAccount != null ? referenceAccount.getUUID() : null,
                        referenceAccount != null ? referenceAccount.getName() : null);
    }

    private Holding mapHolding(SecurityPosition position, CurrencyConverter converter, LocalDate date)
    {
        var security = position.getSecurity();
        var price = position.getPrice();
        Money marketValue = position.calculateValue();
        boolean hasPrice = price.getValue() != 0;

        return new Holding(security.getUUID(), security.getName(), security.getIsin(), security.getTickerSymbol(),
                        security.getCurrencyCode(), BigDecimal.valueOf(position.getShares(), Values.Share.precision()),
                        hasPrice ? new PriceValue(BigDecimal.valueOf(price.getValue(), Values.Quote.precision()),
                                        security.getCurrencyCode()) : null,
                        hasPrice ? price.getDate() : null, moneyValue(marketValue),
                        convertedMoneyValue(marketValue, converter, date));
    }

    private MoneyValue convertedMoneyValue(Money value, CurrencyConverter converter, LocalDate date)
    {
        return canConvert(value, date) ? moneyValue(value.with(converter.at(date))) : null;
    }

    boolean canConvert(Money value, LocalDate date)
    {
        return value.isZero() || canConvert(exchangeRateProviderFactory, value.getCurrencyCode(),
                        client.getBaseCurrency(), date);
    }

    static boolean canConvert(ExchangeRateProviderFactory factory, String currency, String baseCurrency, LocalDate date)
    {
        if (baseCurrency.equals(currency))
            return true;

        var series = factory.getTimeSeries(currency, baseCurrency);
        boolean hasProvider = series.getProvider().isPresent() || !series.getComposition().isEmpty();
        return hasProvider && series.lookupRate(date).isPresent();
    }

    static MoneyValue moneyValue(Money value)
    {
        return new MoneyValue(BigDecimal.valueOf(value.getAmount(), Values.Money.precision()),
                        value.getCurrencyCode());
    }

    private static BigDecimal percentage(double value)
    {
        return BigDecimal.valueOf(value);
    }

    private static BigDecimal percentageOrNull(double value)
    {
        return Double.isFinite(value) ? percentage(value) : null;
    }

}
