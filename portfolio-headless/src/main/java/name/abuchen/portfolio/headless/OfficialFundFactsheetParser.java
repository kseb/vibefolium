package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

@Component
class OfficialFundFactsheetParser
{
    private static final List<String> COUNTRIES = countryLabels();
    private static final List<String> SECTORS = List.of("Communication Services", "Consumer Discretionary", //$NON-NLS-1$ //$NON-NLS-2$
                    "Consumer Staples", "Information Technology", "Financial Services", "Financials", "Health Care", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                    "Healthcare", "Industrials", "Industrial", "Real Estate", "Basic Materials", "Materials", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                    "Technology", "Energy", "Utilities"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    private static final Pattern BREAKDOWN = Pattern.compile(
                    "(?i)(geographical|geographic|country|regional|sector)(?:\\s+benchmark)?\\s+(breakdown|allocation|exposure)"); //$NON-NLS-1$
    private static final Pattern AS_OF = Pattern.compile("(?i)(?:as of|factsheet\\s+)(?:[^0-9]{0,20})?(\\d{1,2}[/.-]\\d{1,2}[/.-]\\d{4})"); //$NON-NLS-1$

    ClassificationSnapshot parse(String provider, String isin, String version, String issuer, byte[] pdf)
                    throws ClassificationProviderException
    {
        String text;
        try (var document = Loader.loadPDF(pdf))
        {
            var stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            text = stripper.getText(document).replace('\u00a0', ' ');
        }
        catch (IOException e)
        {
            throw new ClassificationProviderException(ClassificationProviderException.Kind.INVALID_RESPONSE,
                            "Official issuer response is not a readable PDF", e); //$NON-NLS-1$
        }
        return parseText(provider, isin, version, issuer, text);
    }

    ClassificationSnapshot parseText(String provider, String isin, String version, String issuer, String text)
                    throws ClassificationProviderException
    {
        if (!text.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "").contains(isin)) //$NON-NLS-1$ //$NON-NLS-2$
            throw new ClassificationProviderException(ClassificationProviderException.Kind.AMBIGUOUS,
                            "Official factsheet does not contain the requested ISIN"); //$NON-NLS-1$

        int start = firstBreakdown(text);
        if (start < 0)
            throw new ClassificationProviderException(ClassificationProviderException.Kind.INVALID_RESPONSE,
                            "Official factsheet contains no supported exposure section"); //$NON-NLS-1$
        String exposure = text.substring(start, Math.min(text.length(), start + 12_000));
        Map<String, BigDecimal> countries = weights(exposure, COUNTRIES);
        Map<String, BigDecimal> sectors = weights(exposure, SECTORS);
        if (countries.isEmpty() && sectors.isEmpty())
            throw new ClassificationProviderException(ClassificationProviderException.Kind.INVALID_RESPONSE,
                            "Official factsheet contains no weighted country or sector exposure"); //$NON-NLS-1$

        boolean synthetic = text.toLowerCase(Locale.ROOT).contains("synthetical") //$NON-NLS-1$
                        || text.toLowerCase(Locale.ROOT).contains("synthetic replication"); //$NON-NLS-1$
        return new ClassificationSnapshot(provider, isin, version, date(text), "Equity", countries, sectors, null, //$NON-NLS-1$
                        Map.of("resolvedBy", "exact-ISIN", "issuer", issuer, "exposure", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                                        synthetic ? "BENCHMARK" : "FUND")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static int firstBreakdown(String text)
    {
        var matcher = BREAKDOWN.matcher(text);
        return matcher.find() ? matcher.start() : -1;
    }

    private static Map<String, BigDecimal> weights(String text, List<String> labels)
    {
        Map<String, BigDecimal> answer = new LinkedHashMap<>();
        labels.stream().sorted(java.util.Comparator.comparingInt(String::length).reversed()).forEach(label -> {
            Pattern pattern = Pattern.compile("(?i)(?<![A-Za-z])" + Pattern.quote(label) //$NON-NLS-1$
                            + "\\s+([0-9]{1,3}(?:[.,][0-9]{1,4})?)\\s*%"); //$NON-NLS-1$
            var matcher = pattern.matcher(text);
            if (matcher.find())
                answer.put(label, new BigDecimal(matcher.group(1).replace(',', '.')));
        });
        return answer;
    }

    private static List<String> countryLabels()
    {
        var answer = new ArrayList<String>();
        for (String code : Locale.getISOCountries())
            answer.add(new Locale.Builder().setRegion(code).build().getDisplayCountry(Locale.ENGLISH));
        answer.addAll(List.of("United States of America", "South Korea", "Russia", "Turkey", "Vietnam", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                        "Iran", "Bolivia", "Venezuela", "Tanzania", "Moldova", "Brunei")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        return answer.stream().distinct().sorted(Comparator.comparingInt(String::length).reversed()).toList();
    }

    private static LocalDate date(String text)
    {
        var matcher = AS_OF.matcher(text);
        if (!matcher.find()) return null;
        String raw = matcher.group(1).replace('.', '/').replace('-', '/');
        try { return LocalDate.parse(raw, DateTimeFormatter.ofPattern("d/M/uuuu")); } //$NON-NLS-1$
        catch (DateTimeParseException e) { return null; }
    }
}
