package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

interface SecurityClassificationProvider
{
    String id();
    String version();
    boolean supports(ClassificationSecurity security);
    ClassificationSnapshot fetchClassification(ClassificationSecurity security) throws Exception;

    default ClassificationProviderOutcome classify(ClassificationSecurity security)
    {
        if (!supports(security))
            return ClassificationProviderOutcome.unsupported(id(), "Provider does not support this instrument"); //$NON-NLS-1$
        try
        {
            ClassificationSnapshot snapshot = fetchClassification(security);
            return snapshot == null ? ClassificationProviderOutcome.noData(id(), "Provider returned no data") //$NON-NLS-1$
                            : ClassificationProviderOutcome.success(snapshot);
        }
        catch (ClassificationProviderException e)
        {
            return ClassificationProviderOutcome.failure(id(), switch (e.kind())
            {
                case AMBIGUOUS -> ClassificationProviderOutcome.Kind.AMBIGUOUS;
                case UNSUPPORTED -> ClassificationProviderOutcome.Kind.NO_DATA;
                case REMOTE_ERROR -> ClassificationProviderOutcome.Kind.TEMPORARY_FAILURE;
                case INVALID_RESPONSE -> ClassificationProviderOutcome.Kind.INVALID_RESPONSE;
            }, e.getMessage());
        }
        catch (Exception e)
        {
            return ClassificationProviderOutcome.failure(id(), ClassificationProviderOutcome.Kind.TEMPORARY_FAILURE,
                            e.getMessage());
        }
    }
}

enum ClassificationSourceQuality
{
    INFERRED(10), GENERAL_MARKET_METADATA(20), STRUCTURED_AGGREGATOR(30),
    OFFICIAL_FUND_EXPOSURE(40), OFFICIAL_BENCHMARK_EXPOSURE(50);

    final int rank;
    ClassificationSourceQuality(int rank) { this.rank = rank; }
}

enum ClassificationExposureBasis
{
    FUND_HOLDINGS, BENCHMARK, FUND_ALLOCATION, GENERAL_METADATA, INFERRED
}

record ClassificationDimensionSource(ClassificationSourceQuality quality, ClassificationExposureBasis exposureBasis)
{
    static ClassificationDimensionSource general()
    {
        return new ClassificationDimensionSource(ClassificationSourceQuality.GENERAL_MARKET_METADATA,
                        ClassificationExposureBasis.GENERAL_METADATA);
    }
}

record ClassificationProviderOutcome(Kind kind, String provider, ClassificationSnapshot snapshot, String diagnostic)
{
    enum Kind { SUCCESS, NO_DATA, UNSUPPORTED, AMBIGUOUS, TEMPORARY_FAILURE, INVALID_RESPONSE }

    static ClassificationProviderOutcome success(ClassificationSnapshot snapshot)
    { return new ClassificationProviderOutcome(Kind.SUCCESS, snapshot.provider(), snapshot, snapshot.diagnostics()); }
    static ClassificationProviderOutcome noData(String provider, String diagnostic)
    { return new ClassificationProviderOutcome(Kind.NO_DATA, provider, null, diagnostic); }
    static ClassificationProviderOutcome unsupported(String provider, String diagnostic)
    { return new ClassificationProviderOutcome(Kind.UNSUPPORTED, provider, null, diagnostic); }
    static ClassificationProviderOutcome failure(String provider, Kind kind, String diagnostic)
    { return new ClassificationProviderOutcome(kind, provider, null, diagnostic); }
}

record ClassificationSecurity(UUID id, String name, String isin, String ticker, String wkn)
{
    String fingerprint()
    {
        return String.join("|", value(isin), value(ticker), value(wkn)); //$NON-NLS-1$
    }

    private static String value(String value) { return value == null ? "" : value.strip(); } //$NON-NLS-1$
}

record ClassificationSnapshot(String provider, String providerKey, String providerVersion, LocalDate asOfDate,
                String assetClass, Map<String, BigDecimal> countryWeights, Map<String, BigDecimal> sectorWeights,
                String industry, Map<String, String> providerMetadata,
                Map<AutomaticTaxonomy, ClassificationDimensionSource> dimensionSources, String diagnostics)
{
    ClassificationSnapshot(String provider, String providerKey, String providerVersion, LocalDate asOfDate,
                    String assetClass, Map<String, BigDecimal> countryWeights, Map<String, BigDecimal> sectorWeights,
                    String industry, Map<String, String> providerMetadata)
    {
        this(provider, providerKey, providerVersion, asOfDate, assetClass, countryWeights, sectorWeights, industry,
                        providerMetadata, Map.of(), null);
    }

    ClassificationSnapshot
    {
        countryWeights = countryWeights == null ? Map.of() : Map.copyOf(countryWeights);
        sectorWeights = sectorWeights == null ? Map.of() : Map.copyOf(sectorWeights);
        providerMetadata = providerMetadata == null ? Map.of() : Map.copyOf(providerMetadata);
        dimensionSources = dimensionSources == null ? Map.of() : Map.copyOf(dimensionSources);
    }

    ClassificationDimensionSource source(AutomaticTaxonomy taxonomy)
    { return dimensionSources.getOrDefault(taxonomy, ClassificationDimensionSource.general()); }

    ClassificationSnapshot withSources(Map<AutomaticTaxonomy, ClassificationDimensionSource> sources)
    {
        return new ClassificationSnapshot(provider, providerKey, providerVersion, asOfDate, assetClass,
                        countryWeights, sectorWeights, industry, providerMetadata, sources, diagnostics);
    }
}
