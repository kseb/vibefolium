package name.abuchen.portfolio.headless;

import java.io.StringReader;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.apache.commons.csv.CSVFormat;
import org.springframework.stereotype.Component;
import org.springframework.core.annotation.Order;
import org.springframework.beans.factory.annotation.Autowired;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@Component
@Order(10)
class IsharesSecurityClassificationProvider implements SecurityClassificationProvider
{
    private static final String TOKEN = "1509774406454.ajax"; //$NON-NLS-1$
    private static final URI EUROPE_CATALOG = URI.create("https://www.ishares.com/it/investitori-professionali/it/" //$NON-NLS-1$
                    + "product-screener/product-screener-v3.jsn?dcrPath=/templatedata/config/" //$NON-NLS-1$
                    + "product-screener-v3/data/it/it/product-screener/product-screener&siteEntryPassthrough=true"); //$NON-NLS-1$
    private static final URI US_CATALOG = URI.create("https://www.ishares.com/us/product-screener/" //$NON-NLS-1$
                    + "product-screener-v3.jsn?dcrPath=/templatedata/config/product-screener-v3/" //$NON-NLS-1$
                    + "data/en/us-ishares/product-screener-ketto"); //$NON-NLS-1$
    private static final Pattern PRODUCT = Pattern.compile("/(?:products|prodotti)/(\\d{4,9})/"); //$NON-NLS-1$
    private static final Duration CATALOG_AGE = Duration.ofHours(24);

    private final BoundedHttpClient http;
    private final ObjectMapper json;
    private final FundIdentityResolver identities;
    private volatile Catalog catalog;

    @Autowired
    IsharesSecurityClassificationProvider(BoundedHttpClient http, ObjectMapper json, FundIdentityResolver identities)
    {
        this.http = http;
        this.json = json;
        this.identities = identities;
    }

    IsharesSecurityClassificationProvider(BoundedHttpClient http)
    {
        this(http, new ObjectMapper(), null);
    }

    @Override public String id() { return "ISHARES"; } //$NON-NLS-1$
    @Override public String version() { return "official-dynamic-catalog-v2"; } //$NON-NLS-1$
    @Override public boolean supports(ClassificationSecurity security) { return identities != null && identities.isEligibleFund(security); }

    @Override
    public ClassificationSnapshot fetchClassification(ClassificationSecurity security) throws Exception
    {
        String isin = security.isin().strip().toUpperCase(Locale.ROOT);
        Fund fund = catalog().byIsin.get(isin);
        if (fund == null && isin.startsWith("US")) //$NON-NLS-1$
        {
            Set<String> exactTickers = identities.resolve(security).stream().map(FundIdentityResolver.Listing::ticker)
                            .filter(java.util.Objects::nonNull).map(value -> value.toUpperCase(Locale.ROOT))
                            .collect(java.util.stream.Collectors.toSet());
            fund = catalog().usByTicker.entrySet().stream().filter(entry -> exactTickers.contains(entry.getKey()))
                            .map(Map.Entry::getValue).findFirst().orElse(null);
        }
        if (fund == null)
            throw new ClassificationProviderException(ClassificationProviderException.Kind.UNSUPPORTED,
                            "Official iShares catalogs contain no exact product for this ISIN"); //$NON-NLS-1$
        URI uri = URI.create(fund.url());
        try
        {
            return parse(isin, fund, new String(http.get(uri), StandardCharsets.UTF_8));
        }
        catch (ClassificationProviderException e)
        {
            throw e;
        }
        catch (Exception e)
        {
            throw new ClassificationProviderException(ClassificationProviderException.Kind.REMOTE_ERROR,
                            "Official iShares holdings request failed", e); //$NON-NLS-1$
        }
    }

    private Catalog catalog() throws ClassificationProviderException
    {
        Catalog current = catalog;
        if (current != null && Instant.now().isBefore(current.expiresAt)) return current;
        synchronized (this)
        {
            current = catalog;
            if (current != null && Instant.now().isBefore(current.expiresAt)) return current;
            try
            {
                Map<String, Fund> byIsin = parseCatalog(json.readTree(http.get(EUROPE_CATALOG)), false);
                Map<String, Fund> us = parseCatalog(json.readTree(http.get(US_CATALOG)), true);
                current = new Catalog(Map.copyOf(byIsin), Map.copyOf(us), Instant.now().plus(CATALOG_AGE));
                catalog = current;
                return current;
            }
            catch (Exception e)
            {
                throw new ClassificationProviderException(ClassificationProviderException.Kind.REMOTE_ERROR,
                                "Official iShares product catalog could not be loaded", e); //$NON-NLS-1$
            }
        }
    }

    Map<String, Fund> parseCatalog(JsonNode document, boolean us) throws ClassificationProviderException
    {
        JsonNode table = document.path("data").path("tableData"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonNode columns = table.path("columns"); //$NON-NLS-1$
        JsonNode rows = table.path("data"); //$NON-NLS-1$
        if (!columns.isArray() || !rows.isArray())
            throw new ClassificationProviderException(ClassificationProviderException.Kind.INVALID_RESPONSE,
                            "iShares product catalog has no supported table"); //$NON-NLS-1$
        Map<String, Integer> indexes = new LinkedHashMap<>();
        for (int i = 0; i < columns.size(); i++) indexes.put(columns.get(i).path("name").asText(), i); //$NON-NLS-1$
        Map<String, Fund> answer = new LinkedHashMap<>();
        for (JsonNode row : rows)
        {
            String isin = field(row, indexes.get("isin")); //$NON-NLS-1$
            String ticker = field(row, indexes.get("localExchangeTicker")); //$NON-NLS-1$
            String page = field(row, indexes.get("productPageUrl")); //$NON-NLS-1$
            String name = field(row, indexes.get("fundName")); //$NON-NLS-1$
            var matcher = page == null ? null : PRODUCT.matcher(page);
            if (ticker == null || matcher == null || !matcher.find()) continue;
            Fund fund = new Fund(matcher.group(1), safeFileName(ticker), us, isin, name);
            String key = us ? ticker.toUpperCase(Locale.ROOT)
                            : isin == null ? null : isin.toUpperCase(Locale.ROOT);
            if (key != null && answer.putIfAbsent(key, fund) != null)
                throw new ClassificationProviderException(ClassificationProviderException.Kind.AMBIGUOUS,
                                "iShares product catalog contains duplicate exact identifiers"); //$NON-NLS-1$
        }
        return answer;
    }

    private static String field(JsonNode row, Integer index)
    {
        if (index == null || !row.isArray() || index >= row.size()) return null;
        JsonNode value = row.get(index);
        if (value.isArray() && !value.isEmpty()) value = value.get(0);
        return value.isTextual() && !value.asText().isBlank() ? value.asText().strip() : null;
    }

    private static String safeFileName(String ticker)
    {
        return ticker.replaceAll("[^A-Za-z0-9._-]", ""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    ClassificationSnapshot parse(String isin, Fund fund, String body) throws Exception
    {
        String clean = body.replace("\uFEFF", ""); //$NON-NLS-1$ //$NON-NLS-2$
        String[] lines = clean.split("\\R"); //$NON-NLS-1$
        int header = -1;
        LocalDate asOf = null;
        for (int index = 0; index < lines.length; index++)
        {
            String line = lines[index];
            if (line.contains("Weight (%)") && line.contains("Sector") && (line.contains("Location") || line.contains("Country"))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                header = index;
            if (asOf == null && line.toLowerCase(Locale.ROOT).contains("as of")) //$NON-NLS-1$
                asOf = date(line);
        }
        if (header < 0)
            throw new ClassificationProviderException(ClassificationProviderException.Kind.INVALID_RESPONSE,
                            "iShares holdings CSV has no supported header"); //$NON-NLS-1$

        String csv = String.join("\n", java.util.Arrays.copyOfRange(lines, header, lines.length)); //$NON-NLS-1$
        var format = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).setIgnoreEmptyLines(true)
                        .setTrim(true).get();
        Map<String, BigDecimal> countries = new LinkedHashMap<>();
        Map<String, BigDecimal> sectors = new LinkedHashMap<>();
        try (var parser = format.parse(new StringReader(csv)))
        {
            for (var row : parser)
            {
                BigDecimal weight = decimal(row.isMapped("Weight (%)") && row.isSet("Weight (%)") //$NON-NLS-1$ //$NON-NLS-2$
                                ? row.get("Weight (%)") : null); //$NON-NLS-1$
                if (weight == null || weight.signum() <= 0)
                    continue;
                String country = value(row, row.isMapped("Location") ? "Location" : "Country"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                String sector = value(row, "Sector"); //$NON-NLS-1$
                if (country != null) countries.merge(country, weight, BigDecimal::add);
                if (sector != null) sectors.merge(sector, weight, BigDecimal::add);
            }
        }
        if (countries.isEmpty() && sectors.isEmpty())
            throw new ClassificationProviderException(ClassificationProviderException.Kind.INVALID_RESPONSE,
                            "iShares holdings CSV contains no weighted exposure rows"); //$NON-NLS-1$
        return new ClassificationSnapshot(id(), isin, version(), asOf, "Equity", countries, sectors, null, //$NON-NLS-1$
                        Map.of("resolvedBy", "ISIN", "productId", fund.productId), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        ClassificationSources.of(ClassificationSourceQuality.OFFICIAL_FUND_EXPOSURE,
                                        ClassificationExposureBasis.FUND_HOLDINGS, AutomaticTaxonomy.ASSET_CLASS,
                                        AutomaticTaxonomy.COUNTRY, AutomaticTaxonomy.REGION, AutomaticTaxonomy.SECTOR),
                        null);
    }

    private static String value(org.apache.commons.csv.CSVRecord row, String field)
    {
        if (!row.isMapped(field) || !row.isSet(field)) return null;
        String value = row.get(field);
        return value == null || value.isBlank() || "-".equals(value) ? null : value.strip(); //$NON-NLS-1$
    }

    private static BigDecimal decimal(String raw)
    {
        if (raw == null || raw.isBlank() || "-".equals(raw)) return null; //$NON-NLS-1$
        try { return new BigDecimal(raw.replace("%", "").replace(",", "").strip()); } //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        catch (NumberFormatException e) { return null; }
    }

    private static LocalDate date(String line)
    {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("(\\d{1,2}-[A-Za-z]{3}-\\d{2,4})").matcher(line); //$NON-NLS-1$
        if (!matcher.find()) return null;
        String value = matcher.group(1);
        try { return LocalDate.parse(value, DateTimeFormatter.ofPattern(value.length() <= 9 ? "d-MMM-yy" : "d-MMM-uuuu", Locale.ENGLISH)); } //$NON-NLS-1$ //$NON-NLS-2$
        catch (DateTimeParseException e) { return null; }
    }

    record Fund(String productId, String fileName, boolean us, String isin, String name)
    {
        Fund(String productId, String fileName, boolean us) { this(productId, fileName, us, null, null); }
        String url()
        {
            if (us)
                return "https://www.ishares.com/us/products/" + productId + "/fund/1467271812596.ajax?fileType=csv&fileName=" //$NON-NLS-1$ //$NON-NLS-2$
                                + fileName + "_holdings&dataType=fund"; //$NON-NLS-1$
            return "https://www.blackrock.com/lu/individual/products/" + productId + "/fund/" + TOKEN //$NON-NLS-1$ //$NON-NLS-2$
                            + "?dataType=fund&fileName=" + fileName + "_holdings&fileType=csv"; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private record Catalog(Map<String, Fund> byIsin, Map<String, Fund> usByTicker, Instant expiresAt) {}
}
