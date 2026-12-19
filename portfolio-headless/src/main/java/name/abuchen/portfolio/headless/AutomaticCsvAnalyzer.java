package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import name.abuchen.portfolio.headless.ApiDtos.CsvAutomaticAnalysis;
import name.abuchen.portfolio.headless.ApiDtos.CsvCoverage;
import name.abuchen.portfolio.headless.ApiDtos.CsvFieldInference;
import name.abuchen.portfolio.headless.ApiDtos.CsvSourceRecord;

/** Deterministic structural and semantic analysis shared by single and batch CSV imports. */
final class AutomaticCsvAnalyzer
{
    enum Role
    {
        BLANK, STRUCTURAL_METADATA, HEADER, FOOTER, DATA, MALFORMED_DATA
    }

    private static final char[] DELIMITERS = { ',', ';', '\t', '|' };
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}"); //$NON-NLS-1$
    private static final Pattern ISIN = Pattern.compile("[A-Z]{2}[A-Z0-9]{9}[0-9]"); //$NON-NLS-1$
    private static final Pattern IBAN = Pattern.compile("[A-Z]{2}[0-9]{2}[A-Z0-9]{10,30}"); //$NON-NLS-1$
    private static final Pattern NUMBER = Pattern.compile("[+-]?(?:[0-9]{1,3}(?:[.,][0-9]{3})+|[0-9]+)(?:[.,][0-9]+)?-?"); //$NON-NLS-1$

    private static final Map<String, Set<String>> ALIASES = aliases();

    private AutomaticCsvAnalyzer()
    {
    }

    static Result analyze(String content, String encoding)
    {
        Candidate dialect = detectDialect(content);
        List<Record> records = dialect.records;
        int headerIndex = detectHeader(records);
        int width = headerIndex >= 0 ? records.get(headerIndex).cells.size() : 0;
        int lastDataLike = lastDataLike(records, headerIndex, width);
        List<Role> roles = roles(records, headerIndex, width, lastDataLike);
        List<CsvFieldInference> fields = headerIndex >= 0 ? inferFields(records, headerIndex, roles) : List.of();
        return new Result(dialect.delimiter, headerIndex + 1, records, roles, fields, lineEnding(content), encoding);
    }

    private static Candidate detectDialect(String content)
    {
        var candidates = new ArrayList<Candidate>();
        for (char delimiter : DELIMITERS)
        {
            List<Record> records = parse(content, delimiter);
            int header = detectHeader(records);
            double score = dialectScore(records, header);
            candidates.add(new Candidate(delimiter, records, score));
        }
        return candidates.stream().max(Comparator.comparingDouble(Candidate::score)
                        .thenComparingInt(value -> delimiterPreference(value.delimiter))).orElseThrow();
    }

    private static int delimiterPreference(char delimiter)
    {
        return switch (delimiter)
        {
            case ';' -> 4;
            case ',' -> 3;
            case '\t' -> 2;
            default -> 1;
        };
    }

    private static double dialectScore(List<Record> records, int header)
    {
        if (header < 0)
            return -1000;
        int width = records.get(header).cells.size();
        if (width < 2)
            return -500;
        int stable = 0;
        int fragmented = 0;
        int typed = 0;
        for (int index = header + 1; index < records.size() && index <= header + 20; index++)
        {
            Record record = records.get(index);
            if (record.blank())
                continue;
            if (record.cells.size() == width)
            {
                stable++;
                if (record.cells.stream().anyMatch(AutomaticCsvAnalyzer::typedValue))
                    typed++;
            }
            else
                fragmented++;
        }
        return width * 3d + stable * 5d + typed * 2d - fragmented * 4d;
    }

    private static int detectHeader(List<Record> records)
    {
        int best = -1;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (int index = 0; index < records.size() && index < 25; index++)
        {
            Record candidate = records.get(index);
            if (candidate.blank() || candidate.cells.size() < 2)
                continue;
            long nonEmpty = candidate.cells.stream().filter(value -> !value.isBlank()).count();
            Set<String> unique = new HashSet<>();
            long textual = candidate.cells.stream().filter(value -> !value.isBlank())
                            .filter(value -> !typedValue(value)).peek(value -> unique.add(normalize(value))).count();
            int stableBelow = 0;
            int typedBelow = 0;
            for (int row = index + 1; row < records.size() && row <= index + 10; row++)
            {
                Record below = records.get(row);
                if (below.blank())
                    continue;
                if (below.cells.size() == candidate.cells.size())
                {
                    stableBelow++;
                    typedBelow += below.cells.stream().anyMatch(AutomaticCsvAnalyzer::typedValue) ? 1 : 0;
                }
            }
            double aliasEvidence = candidate.cells.stream().map(AutomaticCsvAnalyzer::canonicalMatches)
                            .filter(matches -> !matches.isEmpty()).count() * 5d;
            double score = nonEmpty * 2d + textual * 2d + unique.size() + stableBelow * 4d + typedBelow * 2d
                            + aliasEvidence - index * 0.05d;
            if ((stableBelow > 0 || aliasEvidence >= 5d) && score > bestScore)
            {
                best = index;
                bestScore = score;
            }
        }
        return best;
    }

    private static int lastDataLike(List<Record> records, int header, int width)
    {
        for (int index = records.size() - 1; index > header; index--)
        {
            Record record = records.get(index);
            if (!record.blank() && (record.cells.stream().anyMatch(AutomaticCsvAnalyzer::date)
                            || record.cells.size() == width && record.cells.stream().anyMatch(AutomaticCsvAnalyzer::typedValue)))
                return index;
        }
        return header;
    }

    private static List<Role> roles(List<Record> records, int header, int width, int lastDataLike)
    {
        var answer = new ArrayList<Role>(records.size());
        for (int index = 0; index < records.size(); index++)
        {
            Record record = records.get(index);
            if (record.blank())
                answer.add(Role.BLANK);
            else if (index == header)
                answer.add(Role.HEADER);
            else if (index < header)
                answer.add(Role.STRUCTURAL_METADATA);
            else if (index > lastDataLike)
                answer.add(Role.FOOTER);
            else if (record.cells.size() == width)
                answer.add(Role.DATA);
            else if (record.cells.stream().anyMatch(AutomaticCsvAnalyzer::typedValue))
                answer.add(Role.MALFORMED_DATA);
            else
                answer.add(Role.STRUCTURAL_METADATA);
        }
        return List.copyOf(answer);
    }

    private static List<CsvFieldInference> inferFields(List<Record> records, int header, List<Role> roles)
    {
        List<String> headers = records.get(header).cells;
        var answer = new ArrayList<CsvFieldInference>();
        for (int column = 0; column < headers.size(); column++)
        {
            String source = headers.get(column);
            if (nonBookingColumn(source))
                continue;
            List<String> matches = canonicalMatches(source);
            Map<String, Double> scores = new HashMap<>();
            for (String match : matches)
                scores.put(match, 0.82d);
            List<String> samples = samples(records, header, column, roles);
            addShapeEvidence(scores, samples);
            if (scores.isEmpty())
                continue;
            List<Map.Entry<String, Double>> ranked = scores.entrySet().stream()
                            .sorted(Map.Entry.<String, Double> comparingByValue().reversed()
                                            .thenComparing(Map.Entry.comparingByKey()))
                            .toList();
            double confidence = Math.min(0.99d, ranked.getFirst().getValue());
            List<String> competing = ranked.stream().skip(1)
                            .filter(value -> ranked.getFirst().getValue() - value.getValue() < 0.12d)
                            .map(Map.Entry::getKey).toList();
            var evidence = new ArrayList<String>();
            if (matches.contains(ranked.getFirst().getKey()))
                evidence.add("normalized header alias"); //$NON-NLS-1$
            if (!samples.isEmpty())
                evidence.add("value shapes from " + samples.size() + " rows"); //$NON-NLS-1$ //$NON-NLS-2$
            answer.add(new CsvFieldInference(column, source, ranked.getFirst().getKey(), confidence,
                            List.copyOf(evidence), competing));
        }
        return List.copyOf(answer);
    }

    private static void addShapeEvidence(Map<String, Double> scores, List<String> values)
    {
        if (values.isEmpty())
            return;
        double size = values.size();
        score(scores, "currency", values.stream().filter(value -> CURRENCY.matcher(value.strip().toUpperCase(Locale.ROOT)).matches()).count() / size); //$NON-NLS-1$
        score(scores, "isin", values.stream().filter(value -> ISIN.matcher(compact(value)).matches()).count() / size); //$NON-NLS-1$
        score(scores, "accountIdentifier", values.stream().filter(value -> IBAN.matcher(compact(value)).matches()).count() / size); //$NON-NLS-1$
        score(scores, "amount", values.stream().filter(AutomaticCsvAnalyzer::number).count() / size); //$NON-NLS-1$
        score(scores, "bookingDate", values.stream().filter(AutomaticCsvAnalyzer::date).count() / size); //$NON-NLS-1$
    }

    private static void score(Map<String, Double> scores, String field, double ratio)
    {
        if (ratio >= 0.8d)
            scores.merge(field, 0.55d + ratio * 0.25d, Math::max);
    }

    private static List<String> samples(List<Record> records, int header, int column, List<Role> roles)
    {
        var values = new ArrayList<String>();
        for (int index = header + 1; index < records.size() && values.size() < 20; index++)
        {
            Record record = records.get(index);
            if (roles.get(index) == Role.DATA && column < record.cells.size() && !record.cells.get(column).isBlank())
                values.add(record.cells.get(column));
        }
        return values;
    }

    private static List<String> canonicalMatches(String source)
    {
        String normalized = normalize(source);
        List<String> exact = ALIASES.entrySet().stream().filter(entry -> entry.getValue().contains(normalized))
                        .map(Map.Entry::getKey).sorted().toList();
        if (!exact.isEmpty())
            return exact;
        return ALIASES.entrySet().stream().filter(entry -> entry.getValue().stream()
                        .anyMatch(alias -> alias.length() >= 5 && (normalized.startsWith(alias + " ") //$NON-NLS-1$
                                        || normalized.endsWith(" " + alias)))) //$NON-NLS-1$
                        .map(Map.Entry::getKey).sorted().toList();
    }

    static boolean nonBookingColumn(String header)
    {
        return Set.of("kundennummer", "depotnummer", "customer number", "customer id", "client id",
                        "portfolio number", "account number", "export date", "exported at")
                        .contains(normalize(header));
    }

    static boolean supportsAiMapping(Result csv, int column, String field)
    {
        var headers = csv.records().get(csv.headerRecord() - 1).cells();
        if (column < 0 || column >= headers.size() || nonBookingColumn(headers.get(column)))
            return false;
        var headings = canonicalMatches(headers.get(column));
        boolean known = switch (field)
        {
            case "date" -> headings.contains("bookingDate") || headings.contains("tradeDateTime");
            case "value" -> headings.contains("amount");
            case "currency" -> headings.contains("currency");
            case "type" -> headings.contains("sourceType") || headings.contains("category");
            case "shares" -> headings.contains("shares");
            case "fees" -> headings.contains("fee");
            case "taxes" -> headings.contains("tax");
            case "note" -> headings.stream().anyMatch(Set.of("description", "counterparty", "sourceReference")::contains);
            default -> headings.contains(field);
        };
        if (!headings.isEmpty() && !known)
            return false;
        var values = samples(csv.records(), csv.headerRecord() - 1, column, csv.roles());
        if (values.isEmpty())
            return known;
        return switch (field)
        {
            case "date" -> values.stream().allMatch(AutomaticCsvAnalyzer::date);
            case "value", "shares", "fees", "taxes" -> values.stream().allMatch(AutomaticCsvAnalyzer::number);
            case "currency" -> values.stream().allMatch(value ->
                            name.abuchen.portfolio.money.CurrencyUnit.getInstance(value.strip().toUpperCase(Locale.ROOT)) != null);
            case "isin" -> values.stream().allMatch(value -> ISIN.matcher(compact(value)).matches());
            case "wkn" -> values.stream().allMatch(value -> compact(value).matches("[A-Z0-9]{6}"));
            case "type" -> known || values.stream().noneMatch(AutomaticCsvAnalyzer::typedValue);
            default -> known;
        };
    }

    private static Map<String, Set<String>> aliases()
    {
        var answer = new LinkedHashMap<String, Set<String>>();
        alias(answer, "bookingDate", "buchungstag", "buchungsdatum", "date", "booking date");
        alias(answer, "valueDate", "valuta", "valutadatum", "wertstellung", "value date", "settlement date");
        alias(answer, "tradeDateTime", "geschaeftstag", "geschaftstag", "handelstag", "handelsdatum", "timestamp", "time", "datetime", "trade date");
        alias(answer, "amount", "betrag", "umsatz", "amount", "value", "cash amount", "gesamtbetrag",
                        "gesamtbetrag in kontowahrung", "gesamtbetrag in kontowaehrung", "total amount in account currency");
        alias(answer, "currency", "waehrung", "wahrung", "currency", "currency code", "kontowahrung", "kontowaehrung", "account currency");
        alias(answer, "balance", "saldo", "kontostand", "balance");
        alias(answer, "sourceType", "umsatztyp", "vorgang", "typ", "type", "transaction type", "transaktionstyp", "event");
        alias(answer, "category", "kategorie", "category");
        alias(answer, "description", "buchungstext", "verwendungszweck", "beschreibung", "description", "purpose", "note");
        alias(answer, "securityName", "bezeichnung", "wertpapier", "security", "security name", "asset name");
        alias(answer, "isin", "isin", "symbol");
        alias(answer, "wkn", "wkn", "security identifier");
        alias(answer, "shares", "stueck nominal", "stuck nominal", "stueck nom", "stuck nom", "stueck", "stuck", "stucke", "stuecke", "anteile", "shares", "quantity");
        alias(answer, "price", "ausfuehrungskurs", "ausfuhrungskurs", "kurs", "price");
        alias(answer, "fee", "gebuehr", "gebuhr", "gebuehren", "gebuhren", "fee", "fees", "gebuhren in kontowahrung", "fees in account currency");
        alias(answer, "tax", "steuer", "steuern", "tax", "taxes", "steuern in kontowahrung", "taxes in account currency");
        alias(answer, "grossAmount", "brutto", "bruttobetrag", "gross", "gross amount");
        alias(answer, "originalAmount", "original amount", "ursprungsbetrag", "anlagebetrag", "anlagebetrag in kontowahrung", "investment subtotal");
        alias(answer, "originalCurrency", "original currency", "ursprungswaehrung", "handelswahrung", "trading currency");
        alias(answer, "fxRate", "wechselkurs", "exchange rate", "fx rate");
        alias(answer, "sourceReference", "referenz", "reference", "transaction id", "transaktions id", "id");
        alias(answer, "accountIdentifier", "iban", "konto", "auftragskonto", "account", "account identifier");
        alias(answer, "counterparty", "gegenpartei", "beguenstigter zahlungspflichtiger", "counterparty");
        return Map.copyOf(answer);
    }

    private static void alias(Map<String, Set<String>> target, String field, String... values)
    {
        var normalized = new HashSet<String>();
        for (String value : values)
            normalized.add(normalize(value));
        target.put(field, Set.copyOf(normalized));
    }

    private static boolean typedValue(String value)
    {
        String compact = compact(value);
        return number(value) || date(value) || CURRENCY.matcher(value.strip().toUpperCase(Locale.ROOT)).matches()
                        || ISIN.matcher(compact).matches() || IBAN.matcher(compact).matches();
    }

    private static boolean number(String value)
    {
        String stripped = value.strip().replace(" ", ""); //$NON-NLS-1$ //$NON-NLS-2$
        if (!NUMBER.matcher(stripped).matches())
            return false;
        String normalized = stripped.endsWith("-") ? "-" + stripped.substring(0, stripped.length() - 1) : stripped; //$NON-NLS-1$ //$NON-NLS-2$
        int comma = normalized.lastIndexOf(',');
        int dot = normalized.lastIndexOf('.');
        if (comma > dot)
            normalized = normalized.replace(".", "").replace(',', '.'); //$NON-NLS-1$ //$NON-NLS-2$
        else
            normalized = normalized.replace(",", ""); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            new BigDecimal(normalized);
            return true;
        }
        catch (NumberFormatException e)
        {
            return false;
        }
    }

    private static boolean date(String value)
    {
        String stripped = value.strip();
        if (CsvDottedDates.parse(stripped) != null)
            return true;
        try
        {
            LocalDate.parse(stripped, DateTimeFormatter.ISO_LOCAL_DATE);
            return true;
        }
        catch (DateTimeParseException e)
        {
            try
            {
                OffsetDateTime.parse(stripped, DateTimeFormatter.ISO_OFFSET_DATE_TIME);
                return true;
            }
            catch (DateTimeParseException ignored)
            {
                return false;
            }
        }
    }

    private static List<Record> parse(String content, char delimiter)
    {
        var answer = new ArrayList<Record>();
        var cells = new ArrayList<String>();
        var cell = new StringBuilder();
        var raw = new StringBuilder();
        boolean quoted = false;
        long recordNumber = 1;
        for (int index = 0; index < content.length(); index++)
        {
            char character = content.charAt(index);
            if (character == '"')
            {
                raw.append(character);
                if (quoted && index + 1 < content.length() && content.charAt(index + 1) == '"')
                {
                    cell.append('"');
                    raw.append('"');
                    index++;
                }
                else
                    quoted = !quoted;
            }
            else if (!quoted && character == delimiter)
            {
                raw.append(character);
                cells.add(cell.toString());
                cell.setLength(0);
            }
            else if (!quoted && (character == '\n' || character == '\r'))
            {
                if (character == '\r' && index + 1 < content.length() && content.charAt(index + 1) == '\n')
                    index++;
                cells.add(cell.toString());
                answer.add(new Record(recordNumber++, List.copyOf(cells), raw.toString(), false));
                cells.clear();
                cell.setLength(0);
                raw.setLength(0);
            }
            else
            {
                cell.append(character);
                raw.append(character);
            }
        }
        if (!cells.isEmpty() || !cell.isEmpty() || !raw.isEmpty())
        {
            cells.add(cell.toString());
            answer.add(new Record(recordNumber, List.copyOf(cells), raw.toString(), quoted));
        }
        return List.copyOf(answer);
    }

    private static String normalize(String value)
    {
        String ascii = Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}+", ""); //$NON-NLS-1$ //$NON-NLS-2$
        return ascii.toLowerCase(Locale.ROOT).replace("&", " and ").replaceAll("[^a-z0-9]+", " ").strip(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    private static String compact(String value)
    {
        return value.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", ""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String lineEnding(String content)
    {
        int crlf = occurrences(content, "\r\n"); //$NON-NLS-1$
        int lf = occurrences(content, "\n") - crlf; //$NON-NLS-1$
        int cr = occurrences(content, "\r") - crlf; //$NON-NLS-1$
        if (crlf > 0 && lf == 0 && cr == 0)
            return "CRLF"; //$NON-NLS-1$
        if (lf > 0 && crlf == 0 && cr == 0)
            return "LF"; //$NON-NLS-1$
        if (cr > 0 && crlf == 0 && lf == 0)
            return "CR"; //$NON-NLS-1$
        return "MIXED"; //$NON-NLS-1$
    }

    private static int occurrences(String value, String needle)
    {
        int count = 0;
        for (int index = 0; (index = value.indexOf(needle, index)) >= 0; index += needle.length())
            count++;
        return count;
    }

    private static String hash(String value)
    {
        try
        {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
            return java.util.HexFormat.of().formatHex(digest);
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new IllegalStateException(e);
        }
    }

    record Result(char delimiter, int headerRecord, List<Record> records, List<Role> roles,
                    List<CsvFieldInference> fields, String lineEnding, String encoding)
    {
        CsvAutomaticAnalysis dto(Set<Integer> importedRows, Set<Integer> duplicateRows, Set<Integer> ignoredRows,
                        Map<Integer, String> eventIds)
        {
            return dto(importedRows, duplicateRows, Set.of(), ignoredRows, eventIds);
        }

        CsvAutomaticAnalysis dto(Set<Integer> importedRows, Set<Integer> duplicateRows, Set<Integer> linkedRows,
                        Set<Integer> ignoredRows, Map<Integer, String> eventIds)
        {
            String sourceFileId = hash(records.stream().map(Record::raw).reduce("", (left, right) -> left + "\n" + right)); //$NON-NLS-1$ //$NON-NLS-2$
            var sourceRecords = new ArrayList<CsvSourceRecord>();
            int imported = 0;
            int duplicates = 0;
            int linked = 0;
            int ignoredData = 0;
            int unresolved = 0;
            int data = 0;
            for (int index = 0; index < records.size(); index++)
            {
                Record record = records.get(index);
                Role role = roles.get(index);
                String terminal = null;
                var diagnostics = new ArrayList<String>();
                if (role == Role.DATA || role == Role.MALFORMED_DATA)
                {
                    data++;
                    int row = Math.toIntExact(record.number);
                    if (ignoredRows.contains(row))
                    {
                        terminal = "IGNORED_WITH_REASON"; //$NON-NLS-1$
                        ignoredData++;
                        diagnostics.add("explicitly excluded by the reviewed structural range"); //$NON-NLS-1$
                    }
                    else if (duplicateRows.contains(row))
                    {
                        terminal = "DUPLICATE"; //$NON-NLS-1$
                        duplicates++;
                    }
                    else if (linkedRows.contains(row))
                    {
                        terminal = "LINKED_AS_TRANSFER"; //$NON-NLS-1$
                        linked++;
                    }
                    else if (importedRows.contains(row))
                    {
                        terminal = "IMPORTED"; //$NON-NLS-1$
                        imported++;
                    }
                    else
                    {
                        terminal = "UNRESOLVED"; //$NON-NLS-1$
                        unresolved++;
                        diagnostics.add(role == Role.MALFORMED_DATA ? "record width differs inside data region" //$NON-NLS-1$
                                        : "no transaction candidate accounts for this data record"); //$NON-NLS-1$
                    }
                }
                else
                {
                    terminal = "IGNORED_WITH_REASON"; //$NON-NLS-1$
                    diagnostics.add("structural role: " + role); //$NON-NLS-1$
                }
                sourceRecords.add(new CsvSourceRecord(sourceFileId, record.number, hash(record.raw.strip()),
                                role.name(), terminal, eventIds.get(Math.toIntExact(record.number)),
                                List.copyOf(diagnostics)));
            }
            int structural = records.size() - data;
            var coverage = new CsvCoverage(records.size(), structural, data, imported, duplicates, linked, ignoredData,
                            unresolved);
            if (!coverage.reconciled())
                throw new IllegalStateException("CSV row-accounting invariant violated"); //$NON-NLS-1$
            boolean ambiguous = encoding.startsWith("Windows-1252"); //$NON-NLS-1$
            List<String> encodingDiagnostics = ambiguous
                            ? List.of("legacy Western European bytes are compatible with Windows-1252 and may also be valid ISO-8859-1") //$NON-NLS-1$
                            : List.of("decoded without replacement characters"); //$NON-NLS-1$
            return new CsvAutomaticAnalysis(lineEnding, "\"", headerRecord, ambiguous, encodingDiagnostics,
                            fields, List.copyOf(sourceRecords), coverage);
        }
    }

    record Record(long number, List<String> cells, String raw, boolean malformedQuote)
    {
        boolean blank()
        {
            return cells.stream().allMatch(String::isBlank);
        }
    }

    private record Candidate(char delimiter, List<Record> records, double score)
    {
    }
}
