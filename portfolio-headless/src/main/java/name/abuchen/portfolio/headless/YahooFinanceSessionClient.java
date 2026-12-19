package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Minimal Yahoo chart transport that mirrors Portfolio Performance's desktop
 * feed: a plain request to the chart endpoint with a randomized user agent and
 * without any crumb or session cookie. Yahoo rate-limits the well-known, fixed
 * browser user agents, so a fresh random agent is generated per request.
 */
class YahooFinanceSessionClient
{
    interface Transport
    {
        Response get(URI uri) throws IOException, InterruptedException;
    }

    record Response(int status, String body)
    {
    }

    private static final String[] QUERY_HOSTS = { "query1.finance.yahoo.com", "query2.finance.yahoo.com" }; //$NON-NLS-1$ //$NON-NLS-2$

    private final Transport transport;

    YahooFinanceSessionClient(Duration timeout)
    {
        HttpClient client = HttpClient.newBuilder().connectTimeout(timeout)
                        .followRedirects(HttpClient.Redirect.NORMAL).build();
        this.transport = uri -> {
            HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout)
                            .header("User-Agent", randomUserAgent()).GET().build(); //$NON-NLS-1$
            HttpResponse<String> response = client.send(request,
                            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Response(response.statusCode(), response.body());
        };
    }

    YahooFinanceSessionClient(Transport transport)
    {
        this.transport = transport;
    }

    String chart(String ticker, Map<String, String> parameters) throws IOException
    {
        validateTicker(ticker);
        IOException failure = null;
        for (String host : QUERY_HOSTS)
        {
            Response response = send(uri("https://" + host + "/v8/finance/chart/" + encode(ticker), parameters)); //$NON-NLS-1$ //$NON-NLS-2$
            if (response.status() == 200 && response.body() != null && !response.body().isBlank())
                return response.body();
            failure = new IOException("Yahoo chart request failed with HTTP " + response.status()); //$NON-NLS-1$
        }
        throw failure != null ? failure : new IOException("Yahoo chart request failed"); //$NON-NLS-1$
    }

    private Response send(URI uri) throws IOException
    {
        try
        {
            return transport.get(uri);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new IOException("Yahoo request interrupted", e); //$NON-NLS-1$
        }
    }

    private static URI uri(String base, Map<String, String> parameters)
    {
        String query = parameters.entrySet().stream().map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue())) //$NON-NLS-1$
                        .collect(java.util.stream.Collectors.joining("&")); //$NON-NLS-1$
        return URI.create(base + (query.isEmpty() ? "" : "?" + query)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String encode(String value)
    {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String randomUserAgent()
    {
        return "Mozilla/5.0 (" + ThreadLocalRandom.current().nextInt(100000, 999999) + ")"; // NOSONAR
    }

    private static void validateTicker(String ticker)
    {
        if (ticker == null || !ticker.matches("[A-Za-z0-9.^=_-]+")) //$NON-NLS-1$
            throw new IllegalArgumentException("Security has no usable Yahoo ticker"); //$NON-NLS-1$
    }
}
