package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import org.springframework.stereotype.Component;

@Component
class BoundedHttpClient
{
    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofSeconds(8)).build();
    private final PortfolioProperties properties;

    BoundedHttpClient(PortfolioProperties properties) { this.properties = properties; }

    byte[] get(URI uri) throws IOException, InterruptedException
    {
        return get(client, uri, false);
    }

    byte[] getOrNull(URI uri) throws IOException, InterruptedException
    {
        return get(client, uri, true);
    }

    byte[] getWithTrustAnchor(URI uri, String classpathResource) throws IOException, InterruptedException
    {
        try (var input = BoundedHttpClient.class.getResourceAsStream(classpathResource))
        {
            if (input == null) throw new IOException("Missing pinned public trust anchor"); //$NON-NLS-1$
            var certificate = CertificateFactory.getInstance("X.509").generateCertificate(input); //$NON-NLS-1$
            KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
            store.load(null, null);
            store.setCertificateEntry("issuer-root", certificate); //$NON-NLS-1$
            TrustManagerFactory managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            managers.init(store);
            SSLContext ssl = SSLContext.getInstance("TLS"); //$NON-NLS-1$
            ssl.init(null, managers.getTrustManagers(), null);
            HttpClient pinned = HttpClient.newBuilder().sslContext(ssl).followRedirects(HttpClient.Redirect.NORMAL)
                            .connectTimeout(Duration.ofSeconds(8)).build();
            return get(pinned, uri, false);
        }
        catch (IOException | InterruptedException e)
        {
            throw e;
        }
        catch (Exception e)
        {
            throw new IOException("Cannot initialize pinned public trust anchor", e); //$NON-NLS-1$
        }
    }

    private byte[] get(HttpClient http, URI uri, boolean missingIsNull) throws IOException, InterruptedException
    {
        var settings = properties.classificationSettings();
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(settings.timeout())
                        .header("Accept", "application/json,text/csv;q=0.9,*/*;q=0.5") //$NON-NLS-1$ //$NON-NLS-2$
                        .header("User-Agent", "PortfolioPerformanceWeb/0.86 automatic-classification") //$NON-NLS-1$ //$NON-NLS-2$
                        .GET().build();
        HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (missingIsNull && response.statusCode() == 404) return null;
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new IOException("Provider returned HTTP " + response.statusCode()); //$NON-NLS-1$
        if (response.body().length > settings.responseLimit())
            throw new IOException("Provider response exceeds configured size limit"); //$NON-NLS-1$
        return response.body();
    }

    byte[] postJson(URI uri, byte[] body, java.util.Map<String, String> headers)
                    throws IOException, InterruptedException
    {
        var settings = properties.classificationSettings();
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(settings.timeout())
                        .header("Accept", "application/json") //$NON-NLS-1$ //$NON-NLS-2$
                        .header("Content-Type", "application/json") //$NON-NLS-1$ //$NON-NLS-2$
                        .header("User-Agent", "PortfolioPerformanceWeb/0.86 automatic-classification") //$NON-NLS-1$ //$NON-NLS-2$
                        .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        headers.forEach(builder::header);
        HttpResponse<byte[]> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() < 200 || response.statusCode() >= 300)
        {
            String detail = new String(response.body(), StandardCharsets.UTF_8).replaceAll("[\\r\\n]", " "); //$NON-NLS-1$ //$NON-NLS-2$
            if (detail.length() > 160) detail = detail.substring(0, 160);
            throw new IOException("Provider returned HTTP " + response.statusCode() //$NON-NLS-1$
                            + (detail.isBlank() ? "" : ": " + detail)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (response.body().length > settings.responseLimit())
            throw new IOException("Provider response exceeds configured size limit"); //$NON-NLS-1$
        return response.body();
    }
}
