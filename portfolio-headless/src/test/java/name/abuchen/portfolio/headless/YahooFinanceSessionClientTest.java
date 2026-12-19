package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class YahooFinanceSessionClientTest
{
    @Test
    void sendsChartRequestToYahooHostWithParameters() throws Exception
    {
        FakeTransport transport = new FakeTransport(response(200, "quotes")); //$NON-NLS-1$
        var client = new YahooFinanceSessionClient(transport);

        assertThat(client.chart("APC.DE", Map.of("range", "5d", "interval", "1d"))).isEqualTo("quotes"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertThat(transport.uris).hasSize(1);
        assertThat(transport.uris.getFirst().getHost()).isEqualTo("query1.finance.yahoo.com"); //$NON-NLS-1$
        assertThat(transport.uris.getFirst().getPath()).isEqualTo("/v8/finance/chart/APC.DE"); //$NON-NLS-1$
        assertThat(transport.uris.getFirst().getRawQuery()).contains("range=5d", "interval=1d"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    void fallsBackToSecondHostOnFailedRequest() throws Exception
    {
        FakeTransport transport = new FakeTransport(response(429, "rate limited"), response(200, "quotes")); //$NON-NLS-1$ //$NON-NLS-2$
        var client = new YahooFinanceSessionClient(transport);

        assertThat(client.chart("NVDA", Map.of("interval", "1d"))).isEqualTo("quotes"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertThat(transport.uris).hasSize(2);
        assertThat(transport.uris.getFirst().getHost()).isEqualTo("query1.finance.yahoo.com"); //$NON-NLS-1$
        assertThat(transport.uris.getLast().getHost()).isEqualTo("query2.finance.yahoo.com"); //$NON-NLS-1$
    }

    @Test
    void rejectsUnsafeTicker() throws Exception
    {
        var client = new YahooFinanceSessionClient(new FakeTransport());

        assertThatThrownBy(() -> client.chart("A B", Map.of())).isInstanceOf(IllegalArgumentException.class); //$NON-NLS-1$
    }

    private static YahooFinanceSessionClient.Response response(int status, String body)
    {
        return new YahooFinanceSessionClient.Response(status, body);
    }

    private static final class FakeTransport implements YahooFinanceSessionClient.Transport
    {
        private final ArrayDeque<YahooFinanceSessionClient.Response> responses = new ArrayDeque<>();
        private final List<URI> uris = new ArrayList<>();

        FakeTransport(YahooFinanceSessionClient.Response... responses)
        {
            this.responses.addAll(List.of(responses));
        }

        @Override
        public YahooFinanceSessionClient.Response get(URI uri)
        {
            uris.add(uri);
            return responses.remove();
        }
    }
}
