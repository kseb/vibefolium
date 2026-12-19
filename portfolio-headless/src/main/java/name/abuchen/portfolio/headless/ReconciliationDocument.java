package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.ReconciliationModel.*;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.web.multipart.MultipartFile;

import name.abuchen.portfolio.pdfbox3.PDFBox3Adapter;

final class ReconciliationDocument implements MultipartFile
{
    private static final Pattern NAMED_DATE = Pattern.compile(
                    "(?iu)([0-9]{1,2})\\s+(Jan|Feb|März|Mär|Apr|Mai|Jun|Jul|Aug|Sept?|Okt|Nov|Dez)\\.?\\s+([0-9]{4})");
    private static final Pattern DATE = Pattern.compile(
                    "(?<![0-9])(?:[0-9]{4}-[0-9]{2}-[0-9]{2}|" + CsvDottedDates.PATTERN + "|"
                                    + NAMED_DATE.pattern() + ")(?![0-9])");
    private static final Pattern DECIMAL = Pattern.compile("(?<![A-Za-z0-9])[-+−]?(?:[0-9]{1,3}(?:[.,][0-9]{3})+|[0-9]+)(?:[.,][0-9]+)?(?![A-Za-z0-9])");
    private static final Pattern FINANCIAL_WORD = Pattern.compile("(?i)\\b(?:[A-Z]{3}|ISIN|WKN|Datum|Buchungstag|Buchungsdatum|Geschäftstag|Wertstellung|Valutadatum|Handelsdatum|Transaktionstyp|Stücke|Kontowährung|Handelswährung|Gesamtbetrag|Anlagebetrag|Kundennummer|Depotnummer|Ausführungszeitpunkt|Betrag|Währung|Waehrung|Umsatztyp|Umsatzliste|Buchungstext|Verwendungszweck|Vorgang|Erklärung|Tagesgeld|Girokonto|Stück|STK|Nominale|Ausführungskurs|Umsatz|Giro|USD|EUR|CHF|datetime|date|amount|original_amount|fx_rate|balance|price|fee|tax|value|currency|shares|symbol|type|category|description|transaction|buy|sell|deposit|withdrawal|interest|taxes|dividend|distribution|kontostand|saldo|zinsen|steuer|gebühr|überweisung|belastung|gutschrift|kauf|verkauf|cash|position|konto|depot|brokerage|erläuterungen|wert|valuta|belastung|gutschrift|perioden-kontoauszug|coupons|keine transaktionen|keine umsätze|keine buchungen|no transactions|no activity|no bookings|opening balance|closing balance|ending balance|previous balance|anfangssaldo|endsaldo|zinsgutschrift|sollzinsen|steuerabzug|steuererstattung|gebührenerstattung|interest payment|interest charge|fee refund|tax refund|withholding tax|einzahlung|auszahlung)\\b");
    private static final Pattern IBAN = Pattern.compile("(?i)\\b[A-Z]{2}[0-9]{2}(?:[ ]?[A-Z0-9]){11,30}\\b");
    private static final Pattern ISIN = Pattern.compile("\\b[A-Z]{2}[A-Z0-9]{9}[0-9]\\b");
    private final String id = UUID.randomUUID().toString();
    private final String name;
    private final byte[] bytes;
    private final boolean pdf;
    private final AutomaticCsvAnalyzer.Result csv;
    private final ReconciliationCsvPositions positions;
    private final List<Line> lines;

    ReconciliationDocument(MultipartFile upload) throws IOException
    {
        String original = upload.getOriginalFilename();
        name = original == null ? "" : original.replace('\\', '/').replaceFirst("^.*/", "");
        if (name.isBlank() || name.length() > 250 || !name.matches("(?is).*\\.(csv|pdf)"))
            throw new IllegalArgumentException("Upload a CSV or PDF with a valid filename");
        bytes = upload.getBytes();
        pdf = name.toLowerCase(Locale.ROOT).endsWith(".pdf");
        if (pdf)
        {
            if (bytes.length < 5 || !new String(bytes, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-"))
                throw new IllegalArgumentException("The file does not have a PDF header");
            csv = null;
            Path temp = temporaryPdf();
            List<Line> extracted;
            try
            {
                extracted = numbered(new PDFBox3Adapter().convertToText(temp.toFile()));
            }
            catch (IOException e)
            {
                extracted = List.of();
            }
            finally
            {
                Files.deleteIfExists(temp);
            }
            lines = extracted;
        }
        else
        {
            String text = decode(bytes);
            csv = AutomaticCsvAnalyzer.analyze(text, "UTF-8");
            lines = csv.records().stream().map(record -> new Line(Math.toIntExact(record.number()), String.join(" | ", record.cells()))).toList();
        }
        positions = ReconciliationCsvPositions.read(this);
    }

    String id() { return id; }
    ReconciliationDocument withoutCsvRows(java.util.Set<Integer> rows)
    {
        if (rows.isEmpty())
            return this;
        String content = csv.records().stream().map(record -> rows.contains(Math.toIntExact(record.number())) ? "" : record.raw())
                        .collect(java.util.stream.Collectors.joining("\n"));
        return new ReconciliationDocument(this, content.getBytes(StandardCharsets.UTF_8));
    }

    private ReconciliationDocument(ReconciliationDocument original, byte[] filtered)
    {
        name = original.name;
        bytes = filtered;
        pdf = false;
        csv = original.csv;
        positions = original.positions;
        lines = original.lines;
    }
    boolean pdf() { return pdf; }
    boolean hasReadableText() { return lines.stream().anyMatch(line -> line.text().codePoints().anyMatch(Character::isLetterOrDigit)); }
    List<Line> lines() { return lines; }
    AutomaticCsvAnalyzer.Result csv() { return csv; }
    ReconciliationCsvPositions positions() { return positions; }
    Line line(int number) { return lines.stream().filter(line -> line.number() == number).findFirst().orElse(null); }

    FileInfo info()
    {
        var preview = lines.stream().limit(500).map(line -> new PreviewLine(line.number(), line.text(),
                        pdf ? null : csv.records().get(line.number() - 1).cells())).toList();
        return new FileInfo(id, name, pdf, hasReadableText(), preview, pdf ? 0 : csv.headerRecord(), lines.size());
    }

    Path temporaryPdf() throws IOException
    {
        Path path = Files.createTempFile("portfolio-reconciliation-", ".pdf");
        try
        {
            Files.write(path, bytes);
            return path;
        }
        catch (IOException e)
        {
            Files.deleteIfExists(path);
            throw e;
        }
    }

    static List<Line> numbered(String text)
    {
        var result = new ArrayList<Line>();
        var rows = text.split("\\R", -1);
        for (int i = 0; i < rows.length; i++)
            if (!rows[i].isBlank())
                result.add(new Line(i + 1, rows[i]));
        return List.copyOf(result);
    }

    // Export financial tokens rather than attempting to identify arbitrary names in free text.
    static String minimized(String text)
    {
        var clean = IBAN.matcher(text).replaceAll(" [redacted] ");
        var pattern = Pattern.compile(DATE.pattern() + "|" + ISIN.pattern() + "|" + DECIMAL.pattern() + "|"
                        + FINANCIAL_WORD.pattern() + "|[|;]");
        var matcher = pattern.matcher(clean);
        var result = new ArrayList<String>();
        while (matcher.find())
        {
            String token = matcher.group();
            // Standalone long numbers may be account identifiers. ISINs and dates are recognized separately.
            if (token.matches("[0-9]{7,}"))
                continue;
            // The case-insensitive financial vocabulary must not admit arbitrary three-letter words.
            if (token.matches("(?i)[A-Z]{3}") && !token.matches("(?i)EUR|USD|CHF|GBP|JPY|CAD|AUD|HKD|SEK|NOK|DKK|PLN|BTC|ETH|SOL|STK|WKN|BUY|FEE|TAX"))
                continue;
            result.add(token);
        }
        return String.join(" ", result);
    }

    static List<LocalDate> dates(String text)
    {
        var result = new ArrayList<LocalDate>();
        var matcher = DATE.matcher(text);
        while (matcher.find())
        {
            String value = matcher.group();
            try
            {
                var named = NAMED_DATE.matcher(value);
                if (named.matches())
                {
                    String month = named.group(2).substring(0, 3).toLowerCase(Locale.ROOT);
                    int number = List.of("jan", "feb", "mär", "apr", "mai", "jun", "jul", "aug", "sep", "okt", "nov", "dez")
                                    .indexOf(month) + 1;
                    result.add(LocalDate.of(Integer.parseInt(named.group(3)), number, Integer.parseInt(named.group(1))));
                }
                else if (value.contains("-"))
                    result.add(LocalDate.parse(value));
                else
                {
                    var date = CsvDottedDates.parse(value);
                    if (date != null)
                        result.add(date);
                }
            }
            catch (java.time.DateTimeException e)
            {
                // An invalid calendar date is not evidence.
            }
        }
        return result;
    }

    static List<java.math.BigDecimal> amounts(String text, boolean german)
    {
        var matcher = DECIMAL.matcher(DATE.matcher(IBAN.matcher(text).replaceAll(" ")).replaceAll(" "));
        var result = new ArrayList<java.math.BigDecimal>();
        while (matcher.find())
        {
            String value = matcher.group().replace('−', '-');
            try
            {
                result.add(new java.math.BigDecimal(german || value.contains(",")
                                ? value.replace(".", "").replace(',', '.') : value));
            }
            catch (NumberFormatException e)
            {
                // An invalid number is not evidence.
            }
        }
        return result;
    }

    private static String decode(byte[] bytes)
    {
        try
        {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes)).toString().replaceFirst("^\\uFEFF", "");
        }
        catch (CharacterCodingException e)
        {
            return new String(bytes, java.nio.charset.Charset.forName("windows-1252"));
        }
    }

    @Override public String getName() { return "files"; }
    @Override public String getOriginalFilename() { return name; }
    @Override public String getContentType() { return pdf ? "application/pdf" : "text/csv"; }
    @Override public boolean isEmpty() { return bytes.length == 0; }
    @Override public long getSize() { return bytes.length; }
    @Override public byte[] getBytes() { return bytes.clone(); }
    @Override public InputStream getInputStream() { return new ByteArrayInputStream(bytes); }
    @Override public void transferTo(File destination) throws IOException { Files.write(destination.toPath(), bytes); }
}
