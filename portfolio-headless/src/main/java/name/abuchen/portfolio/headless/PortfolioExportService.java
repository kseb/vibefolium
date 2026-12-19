package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Comparator;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.springframework.stereotype.Service;

import name.abuchen.portfolio.headless.ApiDtos.ExportValidation;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;
import name.abuchen.portfolio.model.SaveFlag;

@Service
class PortfolioExportService
{
    record ExportedPortfolio(byte[] content, String fileName, ExportValidation validation) {}

    ExportedPortfolio export(String workspaceName, Client source)
    {
        PortfolioFileImportService.configureHeadlessPlatform();
        Path temporary = null;
        try
        {
            Client exported = ClientFactory.duplicate(source);
            exported.getTaxonomies().stream().flatMap(taxonomy -> taxonomy.getAllClassifications().stream())
                            .flatMap(classification -> classification.getAssignments().stream()).forEach(assignment -> {
                                assignment.setData(ClassificationMetadata.SOURCE_TYPE, null);
                                assignment.setData(ClassificationMetadata.PROVIDER, null);
                                assignment.setData(ClassificationMetadata.PROVIDER_KEY, null);
                                assignment.setData(ClassificationMetadata.PROVIDER_VERSION, null);
                                assignment.setData(ClassificationMetadata.PROVIDER_QUALITY, null);
                                assignment.setData(ClassificationMetadata.EXPOSURE_BASIS, null);
                                assignment.setData(ClassificationMetadata.NORMALIZATION_VERSION, null);
                                assignment.setData(ClassificationMetadata.AS_OF_DATE, null);
                                assignment.setData(ClassificationMetadata.LAST_REFRESHED_AT, null);
                            });
            temporary = Files.createTempFile("portfolio-export-", ".xml"); //$NON-NLS-1$ //$NON-NLS-2$
            ClientFactory.exportAs(exported, temporary.toFile(), null, EnumSet.of(SaveFlag.XML));
            Client reloaded = ClientFactory.load(temporary.toFile(), null, new NullProgressMonitor());
            ExportValidation validation = validate(exported, reloaded);
            return new ExportedPortfolio(Files.readAllBytes(temporary), safeFileName(workspaceName), validation);
        }
        catch (IOException | RuntimeException e)
        {
            throw new PortfolioLoadException("The database workspace could not be exported as a validated Portfolio Performance file", e); //$NON-NLS-1$
        }
        finally
        {
            if (temporary != null)
                try
                {
                    Files.deleteIfExists(temporary);
                }
                catch (IOException ignore)
                {
                    // The response no longer depends on the temporary file.
                }
        }
    }

    private static ExportValidation validate(Client expected, Client actual)
    {
        require(Objects.equals(expected.getBaseCurrency(), actual.getBaseCurrency()), "base currency"); //$NON-NLS-1$
        require(accountSignatures(expected).equals(accountSignatures(actual)), "accounts"); //$NON-NLS-1$
        require(portfolioSignatures(expected).equals(portfolioSignatures(actual)), "portfolios"); //$NON-NLS-1$
        require(securitySignatures(expected).equals(securitySignatures(actual)), "securities and prices"); //$NON-NLS-1$
        require(transactionSignatures(expected).equals(transactionSignatures(actual)), "transactions and units"); //$NON-NLS-1$
        require(taxonomySignatures(expected).equals(taxonomySignatures(actual)), "taxonomies and assignments"); //$NON-NLS-1$

        PortfolioService expectedService = new PortfolioService(expected);
        PortfolioService actualService = new PortfolioService(actual);
        var expectedOverview = expectedService.getOverview();
        var actualOverview = actualService.getOverview();
        require(equalOverview(expectedOverview, actualOverview), "current valuation and holdings"); //$NON-NLS-1$
        LocalDate today = LocalDate.now();
        List<LocalDate> starts = List.of(today.withDayOfYear(1).minusDays(1), today.minusYears(1),
                        earliest(expected).minusDays(1));
        for (LocalDate start : starts)
            if (start.isBefore(today))
                require(expectedService.getPerformance(start, today).equals(actualService.getPerformance(start, today)),
                                "performance from " + start); //$NON-NLS-1$

        int historical = expected.getSecurities().stream().mapToInt(security -> security.getPrices().size()).sum();
        int latest = (int) expected.getSecurities().stream().filter(security -> security.getLatest() != null).count();
        int transactions = expected.getAccounts().stream().mapToInt(account -> account.getTransactions().size()).sum()
                        + expected.getPortfolios().stream().mapToInt(portfolio -> portfolio.getTransactions().size()).sum();
        int units = expected.getAccounts().stream().flatMap(account -> account.getTransactions().stream())
                        .mapToInt(transaction -> (int) transaction.getUnits().count()).sum()
                        + expected.getPortfolios().stream().flatMap(portfolio -> portfolio.getTransactions().stream())
                                        .mapToInt(transaction -> (int) transaction.getUnits().count()).sum();
        int classifications = expected.getTaxonomies().stream()
                        .mapToInt(taxonomy -> taxonomy.getAllClassifications().size()).sum();
        int assignments = expected.getTaxonomies().stream().flatMap(taxonomy -> taxonomy.getAllClassifications().stream())
                        .mapToInt(classification -> classification.getAssignments().size()).sum();
        return new ExportValidation(expected.getAccounts().size(), expected.getPortfolios().size(),
                        expected.getSecurities().size(), historical, latest, transactions, units,
                        expected.getTaxonomies().size(), classifications, assignments, true);
    }

    private static List<String> accountSignatures(Client client)
    {
        return client.getAccounts().stream().map(account -> List.of(account.getUUID(), account.getName(),
                        nullable(account.getCurrencyCode()), nullable(account.getNote()), account.isRetired()).toString()).toList();
    }

    private static boolean equalOverview(ApiDtos.Overview expected, ApiDtos.Overview actual)
    {
        // PP snapshots expose positions from an identity map; save/reload can therefore change presentation order.
        // Identity and every exact supplied value remain authoritative, not that incidental iteration order.
        var expectedHoldings = expected.holdings().stream().sorted(Comparator.comparing(ApiDtos.Holding::securityId)).toList();
        var actualHoldings = actual.holdings().stream().sorted(Comparator.comparing(ApiDtos.Holding::securityId)).toList();
        return Objects.equals(expected.valuationDate(), actual.valuationDate())
                        && Objects.equals(expected.baseCurrency(), actual.baseCurrency())
                        && Objects.equals(expected.totalCurrentValue(), actual.totalCurrentValue())
                        && Objects.equals(expected.totalCashValue(), actual.totalCashValue())
                        && Objects.equals(expected.totalSecuritiesValue(), actual.totalSecuritiesValue())
                        && Objects.equals(expected.accounts(), actual.accounts())
                        && Objects.equals(expected.portfolios(), actual.portfolios())
                        && Objects.equals(expectedHoldings, actualHoldings);
    }

    private static List<String> portfolioSignatures(Client client)
    {
        return client.getPortfolios().stream().map(portfolio -> List.of(portfolio.getUUID(), portfolio.getName(),
                        nullable(portfolio.getNote()), portfolio.isRetired(), portfolio.getReferenceAccount() == null
                                        ? "" : portfolio.getReferenceAccount().getUUID()).toString()).toList(); //$NON-NLS-1$
    }

    private static List<String> securitySignatures(Client client)
    {
        return client.getSecurities().stream().map(security -> List.of(security.getUUID(), security.getName(),
                        nullable(security.getIsin()), nullable(security.getWkn()), nullable(security.getTickerSymbol()),
                        nullable(security.getCurrencyCode()), nullable(security.getNote()), security.isRetired(),
                        security.getProperties().toList().toString(), security.getPrices().toString(),
                        nullable(security.getLatest())).toString()).toList();
    }

    private static List<String> transactionSignatures(Client client)
    {
        return java.util.stream.Stream.concat(
                        client.getAccounts().stream().flatMap(owner -> owner.getTransactions().stream()
                                        .map(transaction -> transaction(owner.getUUID(), transaction))),
                        client.getPortfolios().stream().flatMap(owner -> owner.getTransactions().stream()
                                        .map(transaction -> transaction(owner.getUUID(), transaction)))).sorted().toList();
    }

    private static String transaction(String owner, name.abuchen.portfolio.model.Transaction transaction)
    {
        String type = transaction instanceof name.abuchen.portfolio.model.AccountTransaction account
                        ? account.getType().name()
                        : ((name.abuchen.portfolio.model.PortfolioTransaction) transaction).getType().name();
        var crossEntry = transaction.getCrossEntry();
        return List.of(owner, transaction.getUUID(), type, transaction.getDateTime(), transaction.getCurrencyCode(),
                        transaction.getAmount(), transaction.getShares(),
                        transaction.getSecurity() == null ? "" : transaction.getSecurity().getUUID(), //$NON-NLS-1$
                        crossEntry == null ? "" : crossEntry.getClass().getName(), //$NON-NLS-1$
                        crossEntry == null ? "" : crossEntry.getCrossTransaction(transaction).getUUID(), //$NON-NLS-1$
                        crossEntry == null ? "" : crossEntry.getCrossOwner(transaction).getUUID(), //$NON-NLS-1$
                        transaction.getUnits().map(unit -> List.of(unit.getType(), unit.getAmount(),
                                        nullable(unit.getForex()), nullable(unit.getExchangeRate())).toString()).toList()).toString();
    }

    private static List<String> taxonomySignatures(Client client)
    {
        return client.getTaxonomies().stream().map(taxonomy -> List.of(taxonomy.getId(), taxonomy.getName(),
                        nullable(taxonomy.getSource()), nullable(taxonomy.getDimensions()),
                        taxonomy.getAllClassifications().stream().map(classification -> List.of(classification.getId(),
                                        classification.getName(), nullable(classification.getColor()),
                                        classification.getWeight(), classification.getRank(),
                                        classification.getAssignments().stream().map(assignment -> List.of(
                                                        assignment.getInvestmentVehicle().getUUID(), assignment.getWeight(),
                                                        assignment.getRank()).toString()).toList()).toString()).toList()).toString()).toList();
    }

    private static LocalDate earliest(Client client)
    {
        return client.getAllTransactions().stream().map(pair -> pair.getTransaction().getDateTime().toLocalDate())
                        .min(LocalDate::compareTo).orElse(LocalDate.now().minusYears(1));
    }

    private static Object nullable(Object value)
    {
        return value == null ? "" : value; //$NON-NLS-1$
    }

    private static void require(boolean condition, String area)
    {
        if (!condition)
            throw new IllegalStateException("Portfolio Performance export validation failed for " + area); //$NON-NLS-1$
    }

    private static String safeFileName(String name)
    {
        String safe = name == null ? "portfolio" : name.strip().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "-") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        .replaceAll("\\s+", " ").replaceAll("[. ]+$", ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return (safe.isBlank() ? "portfolio" : safe) + ".xml"; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
