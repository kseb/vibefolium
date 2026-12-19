package name.abuchen.portfolio.datatransfer.csv;

import java.util.Optional;

/**
 * Headless-only extensions in the PP CSV package to reuse its package-private
 * extractor base and column definitions. The desktop importer keeps its own
 * extractor list and default.
 */
public final class HeadlessCsvExtractors
{
    public static final String MIXED_TRANSACTIONS = "transaction";

    private HeadlessCsvExtractors()
    {
    }

    public static CSVExtractor mixed(CSVImporter importer)
    {
        return new MixedTransactionCSVExtractor(importer.getClient());
    }

    public static Optional<CSVExtractor> find(CSVImporter importer, String code)
    {
        return switch (code)
        {
            case MIXED_TRANSACTIONS -> Optional.of(mixed(importer));
            case "portfolio-transaction" -> Optional.of(new LegacyPortfolioCSVExtractor(importer.getClient()));
            default -> importer.getExtractorByCode(code);
        };
    }
}
