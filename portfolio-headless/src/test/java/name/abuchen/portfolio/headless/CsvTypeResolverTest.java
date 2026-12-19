package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CsvTypeResolverTest
{
    @ParameterizedTest
    @CsvSource({"Eingang,DEPOSIT", "Ausgang,REMOVAL", "Zinsbelastung,INTEREST_CHARGE", "Zinsen,INTEREST",
                    "Gebühren,FEES", "Gebührenerstattung,FEES_REFUND", "Steuererstattung,TAX_REFUND", "Steuern,TAXES",
                    "Verkauf,SELL", "Kauf,BUY", "DIVIDENDS,DIVIDENDS"})
    void resolvesSpecificTypesBeforeBroaderTerms(String source, String expected)
    {
        assertThat(CsvTypeResolver.automatic(source, "Ordinary booking", "10")).isEqualTo(expected);
    }
}
