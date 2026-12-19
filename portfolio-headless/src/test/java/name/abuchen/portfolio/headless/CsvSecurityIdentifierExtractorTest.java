package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class CsvSecurityIdentifierExtractorTest
{
    @Test
    void extractsTheProvidedSamplesPerLogicalRow()
    {
        List<String> headers = List.of("Buchungstext"); //$NON-NLS-1$
        var first = CsvSecurityIdentifierExtractor.extract(2, List.of(
                        "AM AL CT.WL.ETF DLA WPKNR: ETF151 ISIN: IE0003XJA0J9 Ref. EXAMPLE000000001/2"), //$NON-NLS-1$
                        headers, null, null);
        var second = CsvSecurityIdentifierExtractor.extract(3, List.of(
                        "XTRACK.S+P 500 SWAP UE 1C WPKNR: DBX0F2 ISIN: LU0490618542 Ref. EXAMPLE000000002/2"), //$NON-NLS-1$
                        headers, null, null);
        var third = CsvSecurityIdentifierExtractor.extract(4, List.of(
                        "Auftraggeber: Erika Musterfrau Buchungstext: Testzahlung Ref. EXAMPLE000000003/1"), //$NON-NLS-1$
                        headers, null, null);

        assertThat(first).singleElement().satisfies(value -> {
            assertThat(value.wkn()).isEqualTo("ETF151"); //$NON-NLS-1$
            assertThat(value.isin()).isEqualTo("IE0003XJA0J9"); //$NON-NLS-1$
        });
        assertThat(second).singleElement().satisfies(value -> {
            assertThat(value.wkn()).isEqualTo("DBX0F2"); //$NON-NLS-1$
            assertThat(value.isin()).isEqualTo("LU0490618542"); //$NON-NLS-1$
        });
        assertThat(third).isEmpty();
    }

    @Test
    void normalizesLabelsAndRejectsUnlabelledWknsAndInvalidIsins()
    {
        List<String> headers = List.of("Text"); //$NON-NLS-1$

        assertThat(CsvSecurityIdentifierExtractor.extract(1,
                        List.of("wkn-nr. dbx0f2, isin lu0490618542"), headers, null, null)) //$NON-NLS-1$
                                        .singleElement().satisfies(value -> {
                                            assertThat(value.wkn()).isEqualTo("DBX0F2"); //$NON-NLS-1$
                                            assertThat(value.isin()).isEqualTo("LU0490618542"); //$NON-NLS-1$
                                        });
        assertThat(CsvSecurityIdentifierExtractor.extract(1,
                        List.of("ETF151 Ref. EXAMPLE000000001/2 ISIN IE0003XJA0J8"), headers, null, null)) //$NON-NLS-1$
                                        .isEmpty();
    }

    @Test
    void keepsMultipleSecuritiesAsSeparateCandidates()
    {
        var candidates = CsvSecurityIdentifierExtractor.extract(7,
                        List.of("WPKNR: ETF151 ISIN: IE0003XJA0J9 / WKN: DBX0F2 ISIN: LU0490618542"), //$NON-NLS-1$
                        List.of("Buchungstext"), null, null); //$NON-NLS-1$

        assertThat(candidates).hasSize(2);
        assertThat(candidates).extracting(CsvSecurityIdentifierExtractor.Candidate::wkn)
                        .containsExactlyInAnyOrder("ETF151", "DBX0F2"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    void acceptsIdentifiersFromExplicitColumnsWithoutTextLabels()
    {
        var candidates = CsvSecurityIdentifierExtractor.extract(9, List.of("LU0490618542", "DBX0F2"), //$NON-NLS-1$ //$NON-NLS-2$
                        List.of("ISIN", "WKN"), 0, 1); //$NON-NLS-1$ //$NON-NLS-2$

        assertThat(candidates).singleElement().satisfies(value -> {
            assertThat(value.isin()).isEqualTo("LU0490618542"); //$NON-NLS-1$
            assertThat(value.wkn()).isEqualTo("DBX0F2"); //$NON-NLS-1$
        });
    }

    @Test
    void ignoresIsinShapedUuidFragmentsInReferenceColumns()
    {
        var candidates = CsvSecurityIdentifierExtractor.extract(6,
                        List.of("US6745991058", "019f64c3-6c68-7f7c-a0bf-fc4d1a9f8f96"), //$NON-NLS-1$ //$NON-NLS-2$
                        List.of("symbol", "transaction_id"), 0, null); //$NON-NLS-1$ //$NON-NLS-2$

        assertThat(candidates).singleElement()
                        .satisfies(value -> assertThat(value.isin()).isEqualTo("US6745991058")); //$NON-NLS-1$
    }
}
