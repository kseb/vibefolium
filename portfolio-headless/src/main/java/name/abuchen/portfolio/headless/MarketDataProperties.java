package name.abuchen.portfolio.headless;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
record MarketDataProperties(Duration currentPriceFreshness, Duration postCloseDelay, int providerConcurrency,
                Duration yahooMinimumInterval, Duration yahooInitialCooldown, Duration yahooMaximumCooldown)
{
    MarketDataProperties(
                    @Value("${portfolio.market-data.current-price-freshness:2h}") Duration currentPriceFreshness,
                    @Value("${portfolio.market-data.post-close-delay:1h}") Duration postCloseDelay,
                    @Value("${portfolio.market-data.provider-concurrency:2}") int providerConcurrency,
                    @Value("${portfolio.market-data.yahoo-minimum-interval:1s}") Duration yahooMinimumInterval,
                    @Value("${portfolio.market-data.yahoo-initial-cooldown:1m}") Duration yahooInitialCooldown,
                    @Value("${portfolio.market-data.yahoo-maximum-cooldown:30m}") Duration yahooMaximumCooldown)
    {
        this.currentPriceFreshness = positive(currentPriceFreshness, "current-price-freshness"); //$NON-NLS-1$
        this.postCloseDelay = nonNegative(postCloseDelay, "post-close-delay"); //$NON-NLS-1$
        if (providerConcurrency < 1)
            throw new IllegalArgumentException("provider-concurrency must be at least 1"); //$NON-NLS-1$
        this.providerConcurrency = providerConcurrency;
        this.yahooMinimumInterval = nonNegative(yahooMinimumInterval, "yahoo-minimum-interval"); //$NON-NLS-1$
        this.yahooInitialCooldown = positive(yahooInitialCooldown, "yahoo-initial-cooldown"); //$NON-NLS-1$
        this.yahooMaximumCooldown = positive(yahooMaximumCooldown, "yahoo-maximum-cooldown"); //$NON-NLS-1$
    }

    private static Duration positive(Duration value, String name)
    {
        if (value == null || value.isZero() || value.isNegative())
            throw new IllegalArgumentException(name + " must be positive"); //$NON-NLS-1$
        return value;
    }

    private static Duration nonNegative(Duration value, String name)
    {
        if (value == null || value.isNegative())
            throw new IllegalArgumentException(name + " must not be negative"); //$NON-NLS-1$
        return value;
    }
}
