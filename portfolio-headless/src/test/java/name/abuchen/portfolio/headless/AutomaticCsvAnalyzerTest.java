package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

class AutomaticCsvAnalyzerTest
{
    @Test
    void reconcilesSanitizedFiveFileCorpusWithExactStructuralShapes()
    {
        List<AutomaticCsvAnalyzer.Result> files = List.of( //
                        AutomaticCsvAnalyzer.analyze(prefixedTable(4, 5, false, true), "Windows-1252"), //$NON-NLS-1$
                        AutomaticCsvAnalyzer.analyze(prefixedTable(5, 14, true, true), "UTF-8"), //$NON-NLS-1$
                        AutomaticCsvAnalyzer.analyze(prefixedTable(5, 2, true, false), "UTF-8"), //$NON-NLS-1$
                        AutomaticCsvAnalyzer.analyze(wideTable(70), "UTF-8 (BOM)"), //$NON-NLS-1$
                        AutomaticCsvAnalyzer.analyze(mixedTable(17), "UTF-8")); //$NON-NLS-1$

        assertThat(files).extracting(AutomaticCsvAnalyzer.Result::headerRecord).containsExactly(4, 5, 5, 1, 1);
        assertThat(files).extracting(AutomaticCsvAnalyzer.Result::delimiter).containsExactly(';', ';', ';', ';', ',');
        assertThat(files.stream().mapToInt(file -> file.records().size()).sum()).isEqualTo(131);
        assertThat(files.stream().flatMap(file -> file.roles().stream())
                        .filter(role -> role == AutomaticCsvAnalyzer.Role.DATA).count()).isEqualTo(108);
        assertThat(files.stream().flatMap(file -> file.roles().stream())
                        .filter(role -> role == AutomaticCsvAnalyzer.Role.HEADER).count()).isEqualTo(5);
        assertThat(files.stream().flatMap(file -> file.roles().stream())
                        .filter(role -> role != AutomaticCsvAnalyzer.Role.DATA
                                        && role != AutomaticCsvAnalyzer.Role.HEADER).count()).isEqualTo(18);
    }

    @Test
    void delimiterDetectionIsQuoteAwareAndPreservesTrailingEmptyColumns()
    {
        String csv = "Date;Amount;Purpose;\r\n2026-07-01;\"1.234,56\";\"alpha,beta,gamma\";\r\n"; //$NON-NLS-1$
        var result = AutomaticCsvAnalyzer.analyze(csv, "UTF-8"); //$NON-NLS-1$

        assertThat(result.delimiter()).isEqualTo(';');
        assertThat(result.lineEnding()).isEqualTo("CRLF"); //$NON-NLS-1$
        assertThat(result.records().get(1).cells()).containsExactly("2026-07-01", "1.234,56", //$NON-NLS-1$ //$NON-NLS-2$
                        "alpha,beta,gamma", ""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    void exposesCanonicalMappingsWithConfidenceAndCompetingMeanings()
    {
        String csv = "Buchungstag;Valuta;Umsatz;Währung;ISIN;Stück/Nominal;Gebühr;Steuer;Referenz\n" //$NON-NLS-1$
                        + "01.07.2026;02.07.2026;-1.000,00;EUR;DE0000000001;0,729;2,44-;1,00;REF-1\n"; //$NON-NLS-1$
        var analysis = AutomaticCsvAnalyzer.analyze(csv, "UTF-8").dto(Set.of(), Set.of(), Set.of(), Map.of()); //$NON-NLS-1$

        assertThat(analysis.fieldInferences()).extracting(value -> value.canonicalField()).contains("bookingDate", //$NON-NLS-1$
                        "valueDate", "amount", "currency", "isin", "shares", "fee", "tax", "sourceReference"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
        assertThat(analysis.fieldInferences()).allMatch(value -> value.confidence() >= 0.8d);
        assertThat(analysis.coverage().dataRecords()).isOne();
        assertThat(analysis.coverage().unresolved()).isOne();
        assertThat(analysis.coverage().reconciled()).isTrue();
    }

    @Test
    void distinguishesAccountSettlementFieldsFromExecutionMetadata()
    {
        var csv = AutomaticCsvAnalyzer.analyze("""
                        Kundennummer;Transaktionstyp;Stücke;Handelsdatum;Kontowährung;Valutadatum;Handelswährung;Anlagebetrag in Kontowährung;Gesamtbetrag in Kontowährung
                        1234567;BUY;12;2026-01-05;EUR;2026-01-07;USD;100,00;101,00
                        """, "UTF-8");
        assertThat(AutomaticCsvAnalyzer.supportsAiMapping(csv, 0, "value")).isFalse();
        assertThat(AutomaticCsvAnalyzer.supportsAiMapping(csv, 1, "type")).isTrue();
        assertThat(AutomaticCsvAnalyzer.supportsAiMapping(csv, 2, "shares")).isTrue();
        assertThat(AutomaticCsvAnalyzer.supportsAiMapping(csv, 3, "date")).isTrue();
        assertThat(AutomaticCsvAnalyzer.supportsAiMapping(csv, 4, "currency")).isTrue();
        assertThat(AutomaticCsvAnalyzer.supportsAiMapping(csv, 5, "date")).isFalse();
        assertThat(AutomaticCsvAnalyzer.supportsAiMapping(csv, 6, "currency")).isFalse();
        assertThat(AutomaticCsvAnalyzer.supportsAiMapping(csv, 7, "value")).isFalse();
        assertThat(AutomaticCsvAnalyzer.supportsAiMapping(csv, 8, "value")).isTrue();
    }

    @Test
    void keepsMalformedRecordInsideDataRegionVisible()
    {
        String csv = "Date,Type,Amount\n2026-07-01,BUY,10.00\n2026-07-02,UNKNOWN\n2026-07-03,SELL,12.00\n"; //$NON-NLS-1$
        var result = AutomaticCsvAnalyzer.analyze(csv, "UTF-8"); //$NON-NLS-1$
        var analysis = result.dto(Set.of(2, 4), Set.of(), Set.of(), Map.of());

        assertThat(result.roles()).containsExactly(AutomaticCsvAnalyzer.Role.HEADER, AutomaticCsvAnalyzer.Role.DATA,
                        AutomaticCsvAnalyzer.Role.MALFORMED_DATA, AutomaticCsvAnalyzer.Role.DATA);
        assertThat(analysis.coverage().dataRecords()).isEqualTo(3);
        assertThat(analysis.coverage().imported()).isEqualTo(2);
        assertThat(analysis.coverage().unresolved()).isOne();
        assertThat(analysis.records().get(2).terminalState()).isEqualTo("UNRESOLVED"); //$NON-NLS-1$
    }

    private static String prefixedTable(int headerRow, int dataRows, boolean footer, boolean trailingEmpty)
    {
        var value = new StringBuilder();
        for (int row = 1; row < headerRow; row++)
            value.append(row == 1 ? ";\r\n" : row == headerRow - 1 ? "\r\n" : "Sanitized report\r\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        value.append("Buchungstag;Vorgang;Umsatz;Währung"); //$NON-NLS-1$
        if (trailingEmpty)
            value.append(';');
        value.append("\r\n"); //$NON-NLS-1$
        for (int row = 0; row < dataRows; row++)
        {
            value.append("01.07.2026;Überweisung;").append(row % 2 == 0 ? "1.000,00" : "-1.000,00") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            .append(";EUR"); //$NON-NLS-1$
            if (trailingEmpty)
                value.append(';');
            value.append("\r\n"); //$NON-NLS-1$
        }
        if (footer)
            value.append("\r\nAlter Kontostand;1.000,00\r\n\r\n"); //$NON-NLS-1$
        else
            value.append("\r\n"); //$NON-NLS-1$
        return value.toString();
    }

    private static String wideTable(int rows)
    {
        var value = new StringBuilder("Buchungstag;Valuta;Vorgang;Buchungstext;Verwendungszweck;Betrag;Währung;Saldo;A;B;C;D;E;F;G;H;I;J\r\n"); //$NON-NLS-1$
        for (int row = 0; row < rows; row++)
            value.append("01.07.2026;01.07.2026;Überweisung;Text;Zweck;") //$NON-NLS-1$
                            .append(row < 26 ? "10,00" : "-10,00").append(";EUR;0,00;;;;;;;;;;\r\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return value.toString();
    }

    private static String mixedTable(int rows)
    {
        var value = new StringBuilder("timestamp,category,type,asset_class,symbol,quantity,price,amount,fee,tax,original_amount,original_currency,fx_rate,id,A,B,C,D,E,F,G,H,I\n"); //$NON-NLS-1$
        for (int row = 0; row < rows; row++)
            value.append("2026-07-01T10:00:00.123Z,Cash,").append(row == rows - 1 ? "TAX_OPTIMIZATION" : "BUY") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            .append(",Stock,DE0000000001,1.000000,10.00,").append(row == rows - 1 ? "0" : "-10.00") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            .append(",0,1.00,10.00,EUR,1.0,TX-").append(row).append(",,,,,,,,,\n"); //$NON-NLS-1$ //$NON-NLS-2$
        return value.toString();
    }
}
