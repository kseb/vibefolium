package name.abuchen.portfolio.headless;

import java.util.List;

enum AutomaticTaxonomy
{
    ASSET_CLASS("AUTO_ASSET_CLASS", "Asset Class", List.of("Equity", "Fixed Income", "Cash", "Commodity", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                    "Real Estate", "Crypto", "Other")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    COUNTRY("AUTO_COUNTRY", "Country", List.of()), //$NON-NLS-1$ //$NON-NLS-2$
    REGION("AUTO_REGION", "Region", List.of("North America", "Latin America", "Europe", "Asia Pacific", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                    "Middle East", "Africa", "Other")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    SECTOR("AUTO_SECTOR", "Sector", List.of("Communication Services", "Consumer Discretionary", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                    "Consumer Staples", "Energy", "Financials", "Health Care", "Industrials", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                    "Information Technology", "Materials", "Real Estate", "Utilities", "Other")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

    static final String SOURCE = "portfolio-web:auto:v1"; //$NON-NLS-1$
    final String key;
    final String displayName;
    final List<String> initialClassifications;

    AutomaticTaxonomy(String key, String displayName, List<String> initialClassifications)
    {
        this.key = key;
        this.displayName = displayName;
        this.initialClassifications = initialClassifications;
    }

    String externalId() { return "portfolio-web:" + key.toLowerCase(java.util.Locale.ROOT).replace('_', '-'); } //$NON-NLS-1$
    String rootExternalId() { return externalId() + ":root"; } //$NON-NLS-1$
}
