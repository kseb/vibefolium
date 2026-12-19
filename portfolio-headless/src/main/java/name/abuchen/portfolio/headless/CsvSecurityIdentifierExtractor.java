package name.abuchen.portfolio.headless;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

final class CsvSecurityIdentifierExtractor
{
    private static final Pattern ISIN = Pattern.compile("(?i)(?<![A-Z0-9])([A-Z]{2}[A-Z0-9]{9}[0-9])(?![A-Z0-9])"); //$NON-NLS-1$
    private static final Pattern WKN = Pattern.compile(
                    "(?i)\\b(?:WPKNR|WKN(?:\\s*-?\\s*(?:NR\\.?|NUMMER))?)\\s*:?\\s*([A-Z0-9]{6})(?![A-Z0-9])"); //$NON-NLS-1$
    private static final Pattern BARE_WKN = Pattern.compile("(?i)(?<![A-Z0-9])([A-Z0-9]{6})(?![A-Z0-9])"); //$NON-NLS-1$
    private static final int EXCERPT_LENGTH = 160;

    record Candidate(String id, String isin, String wkn, int columnIndex, String sourceHeader, String excerpt)
    {
        String identity()
        {
            return (isin != null ? isin : "") + "|" + (wkn != null ? wkn : ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    private record Token(String value, int start, int end)
    {
    }

    private CsvSecurityIdentifierExtractor()
    {
    }

    static List<Candidate> extract(int sourceRow, List<String> cells, List<String> headers,
                    Integer explicitIsinColumn, Integer explicitWknColumn)
    {
        return extract(sourceRow, cells, headers, explicitIsinColumn, explicitWknColumn, Set.of());
    }

    static List<Candidate> extract(int sourceRow, List<String> cells, List<String> headers,
                    Integer explicitIsinColumn, Integer explicitWknColumn, Set<String> knownWkns)
    {
        return extract(sourceRow, cells, headers, explicitIsinColumn, explicitWknColumn, knownWkns, false);
    }

    static List<Candidate> extract(int sourceRow, List<String> cells, List<String> headers,
                    Integer explicitIsinColumn, Integer explicitWknColumn, Set<String> knownWkns, boolean dividend)
    {
        var candidates = new ArrayList<Candidate>();
        for (int column = 0; column < cells.size(); column++)
        {
            String value = cells.get(column);
            if (value == null || value.isBlank())
                continue;
            String header = column < headers.size() ? headers.get(column) : "Column " + (column + 1); //$NON-NLS-1$
            boolean scanEmbedded = !referenceColumn(header) || explicitIsinColumn != null && explicitIsinColumn == column
                            || explicitWknColumn != null && explicitWknColumn == column;
            List<Token> isins = scanEmbedded ? tokens(ISIN, value, true) : List.of();
            List<Token> wkns = new ArrayList<>(scanEmbedded ? tokens(WKN, value, false) : List.of());
            // A bare token needs either a known identifier or the dividend report structure below.
            if (scanEmbedded && !knownWkns.isEmpty() && descriptiveColumn(header))
            {
                BARE_WKN.matcher(value).results()
                                .filter(match -> knownWkns.contains(match.group(1).toUpperCase(Locale.ROOT)))
                                .filter(match -> wkns.stream().noneMatch(token -> token.start() == match.start(1)))
                                .forEach(match -> wkns.add(new Token(match.group(1).toUpperCase(Locale.ROOT),
                                                match.start(1), match.end(1))));
            }
            if (dividend && scanEmbedded && descriptiveColumn(header))
            {
                var details = CsvTextIncome.dividendDetails(value);
                if (details != null && wkns.stream().noneMatch(token -> token.start() == details.identifierStart()))
                    wkns.add(new Token(details.wkn(), details.identifierStart(),
                                    details.identifierStart() + details.wkn().length()));
            }
            pair(sourceRow, column, header, value, isins, wkns, candidates);

            if (explicitIsinColumn != null && explicitIsinColumn == column)
            {
                String normalized = value.strip().toUpperCase(Locale.ROOT);
                if (ISIN.matcher(normalized).matches() && validIsin(normalized))
                    candidates.add(candidate(sourceRow, normalized, null, column, header, value, 0));
            }
            if (explicitWknColumn != null && explicitWknColumn == column)
            {
                String normalized = value.strip().toUpperCase(Locale.ROOT);
                if (normalized.matches("[A-Z0-9]{6}")) //$NON-NLS-1$
                    candidates.add(candidate(sourceRow, null, normalized, column, header, value, 0));
            }
        }

        List<Candidate> deduplicated = deduplicate(candidates);
        if (deduplicated.size() == 2)
        {
            Candidate first = deduplicated.get(0);
            Candidate second = deduplicated.get(1);
            Candidate isin = first.isin() != null && first.wkn() == null ? first
                            : second.isin() != null && second.wkn() == null ? second : null;
            Candidate wkn = first.wkn() != null && first.isin() == null ? first
                            : second.wkn() != null && second.isin() == null ? second : null;
            if (isin != null && wkn != null)
                return List.of(candidate(sourceRow, isin.isin(), wkn.wkn(), isin.columnIndex(), isin.sourceHeader(),
                                isin.excerpt(), 0));
        }
        return deduplicated;
    }

    private static boolean descriptiveColumn(String header)
    {
        String value = header.toLowerCase(Locale.ROOT);
        return value.matches(".*(text|purpose|description|note|verwendungszweck|beschreibung|details).*");
    }

    private static boolean referenceColumn(String header)
    {
        String normalized = java.text.Normalizer.normalize(header, java.text.Normalizer.Form.NFD)
                        .replaceAll("\\p{M}+", "").replace('_', ' ').strip().toLowerCase(Locale.ROOT); //$NON-NLS-1$ //$NON-NLS-2$
        return normalized.equals("id") || normalized.contains("transaction id") //$NON-NLS-1$ //$NON-NLS-2$
                        || normalized.contains("transaktions id") || normalized.contains("reference") //$NON-NLS-1$ //$NON-NLS-2$
                        || normalized.contains("referenz") || normalized.contains("mandate") //$NON-NLS-1$ //$NON-NLS-2$
                        || normalized.contains("glaubiger id"); //$NON-NLS-1$
    }

    private static void pair(int sourceRow, int column, String header, String text, List<Token> isins,
                    List<Token> wkns, List<Candidate> answer)
    {
        if (isins.size() == 1 && wkns.size() == 1)
        {
            answer.add(candidate(sourceRow, isins.getFirst().value(), wkns.getFirst().value(), column, header, text,
                            Math.min(isins.getFirst().start(), wkns.getFirst().start())));
            return;
        }

        Set<Integer> usedWkns = new HashSet<>();
        for (Token isin : isins)
        {
            int nearest = -1;
            int distance = Integer.MAX_VALUE;
            for (int index = 0; index < wkns.size(); index++)
            {
                if (usedWkns.contains(index))
                    continue;
                Token wkn = wkns.get(index);
                int candidateDistance = Math.min(Math.abs(isin.start() - wkn.end()), Math.abs(wkn.start() - isin.end()));
                if (candidateDistance < distance)
                {
                    nearest = index;
                    distance = candidateDistance;
                }
            }
            if (nearest >= 0)
            {
                Token wkn = wkns.get(nearest);
                usedWkns.add(nearest);
                answer.add(candidate(sourceRow, isin.value(), wkn.value(), column, header, text,
                                Math.min(isin.start(), wkn.start())));
            }
            else
                answer.add(candidate(sourceRow, isin.value(), null, column, header, text, isin.start()));
        }
        for (int index = 0; index < wkns.size(); index++)
            if (!usedWkns.contains(index))
            {
                Token wkn = wkns.get(index);
                answer.add(candidate(sourceRow, null, wkn.value(), column, header, text, wkn.start()));
            }
    }

    private static List<Token> tokens(Pattern pattern, String text, boolean validateIsin)
    {
        return pattern.matcher(text).results()
                        .map(match -> new Token(match.group(1).toUpperCase(Locale.ROOT), match.start(1), match.end(1)))
                        .filter(token -> !validateIsin || validIsin(token.value())).toList();
    }

    private static List<Candidate> deduplicate(List<Candidate> candidates)
    {
        var answer = new LinkedHashMap<String, Candidate>();
        for (Candidate candidate : candidates)
            answer.putIfAbsent(candidate.identity(), candidate);
        return List.copyOf(answer.values());
    }

    private static Candidate candidate(int sourceRow, String isin, String wkn, int columnIndex, String header,
                    String text, int matchStart)
    {
        String identity = (isin != null ? isin : "") + "|" + (wkn != null ? wkn : ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String id = UUID.nameUUIDFromBytes((sourceRow + "|" + identity).getBytes(StandardCharsets.UTF_8)).toString(); //$NON-NLS-1$
        return new Candidate(id, isin, wkn, columnIndex, header, excerpt(text, matchStart));
    }

    static List<Candidate> separate(int sourceRow, Candidate candidate)
    {
        return List.of(candidate(sourceRow, candidate.isin(), null, candidate.columnIndex(), candidate.sourceHeader(),
                        candidate.excerpt(), 0),
                        candidate(sourceRow, null, candidate.wkn(), candidate.columnIndex(), candidate.sourceHeader(),
                                        candidate.excerpt(), 0));
    }

    private static String excerpt(String text, int matchStart)
    {
        String normalized = text.strip().replaceAll("\\s+", " "); //$NON-NLS-1$ //$NON-NLS-2$
        if (normalized.length() <= EXCERPT_LENGTH)
            return normalized;
        int start = Math.max(0, Math.min(matchStart - EXCERPT_LENGTH / 3, normalized.length() - EXCERPT_LENGTH));
        int end = Math.min(normalized.length(), start + EXCERPT_LENGTH);
        return (start > 0 ? "…" : "") + normalized.substring(start, end) + (end < normalized.length() ? "…" : ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    static boolean validIsin(String value)
    {
        if (value == null || !value.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]")) //$NON-NLS-1$
            return false;
        var digits = new StringBuilder();
        for (char character : value.toCharArray())
        {
            if (Character.isDigit(character))
                digits.append(character);
            else
                digits.append(character - 'A' + 10);
        }
        int sum = 0;
        boolean doubleDigit = false;
        for (int index = digits.length() - 1; index >= 0; index--)
        {
            int digit = digits.charAt(index) - '0';
            if (doubleDigit)
            {
                digit *= 2;
                if (digit > 9)
                    digit -= 9;
            }
            sum += digit;
            doubleDigit = !doubleDigit;
        }
        return sum % 10 == 0;
    }
}
