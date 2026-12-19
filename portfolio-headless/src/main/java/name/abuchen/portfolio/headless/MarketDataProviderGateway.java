package name.abuchen.portfolio.headless;

import java.time.LocalDate;
import java.util.List;

import name.abuchen.portfolio.model.LatestSecurityPrice;
import name.abuchen.portfolio.model.Security;

interface MarketDataProviderGateway
{
    record CurrentQuote(LatestSecurityPrice price, String provider)
    {
    }

    record HistoricalQuotes(List<LatestSecurityPrice> prices, String provider)
    {
        public HistoricalQuotes
        {
            prices = List.copyOf(prices);
        }
    }

    record Listing(String symbol, String name, String exchange, String currency)
    {
    }

    record ListingHistory(Listing listing, List<LatestSecurityPrice> prices, String provider)
    {
        public ListingHistory
        {
            prices = List.copyOf(prices);
        }
    }

    default List<Listing> searchListings(String query) throws Exception
    {
        return List.of();
    }

    default ListingHistory historicalListing(String symbol, LocalDate from, LocalDate to) throws Exception
    {
        throw new java.io.IOException("External benchmarks are unavailable");
    }

    CurrentQuote current(Security security, MarketDataDemandReason reason) throws Exception;

    HistoricalQuotes historical(Security security, LocalDate from, LocalDate to, MarketDataDemandReason reason)
                    throws Exception;

    default boolean isContinuouslyTraded(Security security)
    {
        return false;
    }
}
