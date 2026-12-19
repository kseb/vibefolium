package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class ReconciliationDocumentTest
{
    @Test
    void exposesParsedCellsAndHeaderWithinTheExistingPreviewLimit() throws Exception
    {
        var csv = """
                        Statement export
                        Date;Amount;Note;Reference
                        2026-11-14;12,34;"A | B; first line
                        second line";
                        """ + "2026-11-15;1,00;Another booking;ref\n".repeat(500);
        var document = new ReconciliationDocument(
                        new MockMultipartFile("files", "statement.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)));

        var preview = document.info();
        assertThat(preview.csvHeaderLine()).isEqualTo(2);
        assertThat(preview.lineCount()).isEqualTo(503);
        assertThat(preview.lines()).hasSize(500);
        assertThat(preview.lines().get(2).number()).isEqualTo(3);
        assertThat(preview.lines().get(2).cells()).containsExactly("2026-11-14", "12,34",
                        "A | B; first line\nsecond line", "");
        assertThat(preview.lines().get(2).text()).isEqualTo(document.line(3).text());
    }
    @Test
    void prioritizesUnresolvedRowsWithinTheDisclosedSample() throws Exception
    {
        String csv = "Date;Amount;Note\n" + "2026-11-15;1,00;Transfer\n".repeat(15);
        var document = new ReconciliationDocument(
                        new MockMultipartFile("files", "statement.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)));
        String issue = "Dividend booking requires a security identifier";

        var excerpts = ReconciliationService.excerpts(document, 3, Map.of(15, issue));
        assertThat(excerpts).filteredOn(excerpt -> excerpt.line() > 1)
                        .extracting(ReconciliationModel.Excerpt::line).containsExactly(15, 2, 3);
        assertThat(excerpts).filteredOn(excerpt -> excerpt.line() == 15).singleElement()
                        .satisfies(excerpt -> assertThat(excerpt.issue()).isEqualTo(issue));
    }
}
