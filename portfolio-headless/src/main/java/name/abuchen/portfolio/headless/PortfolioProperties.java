package name.abuchen.portfolio.headless;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import java.time.Duration;

import org.springframework.util.unit.DataSize;

@ConfigurationProperties("portfolio")
public record PortfolioProperties(String dataDirectory, DataSize maxUploadSize, Classification classification)
{
    static final DataSize DEFAULT_MAX_UPLOAD_SIZE = DataSize.ofMegabytes(50);

    @ConstructorBinding
    public PortfolioProperties
    {
        // Canonical constructor selected by Spring Boot configuration binding.
    }

    PortfolioProperties(String dataDirectory, DataSize maxUploadSize)
    {
        this(dataDirectory, maxUploadSize, null);
    }

    public long maxUploadBytes()
    {
        return (maxUploadSize != null ? maxUploadSize : DEFAULT_MAX_UPLOAD_SIZE).toBytes();
    }

    public record Classification(Boolean enabled, Boolean refreshEnabled, Duration refreshInterval, Duration staleAfter,
                    Duration requestTimeout, Integer maxResponseBytes, String openfigiApiKey, Providers providers)
    {
        Classification(Boolean refreshEnabled, Duration refreshInterval, Duration staleAfter,
                        Duration requestTimeout, Integer maxResponseBytes, String openfigiApiKey)
        {
            this(null, refreshEnabled, refreshInterval, staleAfter, requestTimeout, maxResponseBytes, openfigiApiKey, null);
        }

        boolean automaticEnabled() { return enabled == null || enabled; }
        boolean schedulerEnabled() { return automaticEnabled() && (refreshEnabled == null || refreshEnabled); }
        Duration interval() { return refreshInterval != null ? refreshInterval : Duration.ofDays(7); }
        Duration staleAge() { return staleAfter != null ? staleAfter : Duration.ofDays(7); }
        Duration timeout() { return requestTimeout != null ? requestTimeout : Duration.ofSeconds(12); }
        int responseLimit() { return maxResponseBytes != null ? maxResponseBytes : 5_000_000; }

        boolean providerEnabled(String provider)
        {
            if (!automaticEnabled()) return false;
            Providers configured = providers != null ? providers : new Providers(null, null, null, null, null, null);
            return switch (provider)
            {
                case "YAHOO" -> configured.enabled(configured.yahoo()); //$NON-NLS-1$
                case "OPENFIGI" -> configured.enabled(configured.openfigi()); //$NON-NLS-1$
                case "ISHARES" -> configured.enabled(configured.ishares()); //$NON-NLS-1$
                case "AMUNDI" -> configured.enabled(configured.amundi()); //$NON-NLS-1$
                case "XTRACKERS" -> configured.enabled(configured.xtrackers()); //$NON-NLS-1$
                case "VANGUARD" -> configured.enabled(configured.vanguard()); //$NON-NLS-1$
                default -> false;
            };
        }
    }

    public record Providers(Provider yahoo, Provider openfigi, Provider ishares, Provider amundi,
                    Provider xtrackers, Provider vanguard)
    {
        boolean enabled(Provider provider) { return provider == null || provider.enabled == null || provider.enabled; }
    }

    public record Provider(Boolean enabled) {}

    public Classification classificationSettings()
    {
        return classification != null ? classification : new Classification(null, null, null, null, null, null, null, null);
    }
}
