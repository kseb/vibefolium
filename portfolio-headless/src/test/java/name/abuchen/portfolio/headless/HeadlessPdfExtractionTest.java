package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import name.abuchen.portfolio.datatransfer.pdf.ComdirectPDFExtractor;
import name.abuchen.portfolio.datatransfer.pdf.INGDiBaPDFExtractor;
import name.abuchen.portfolio.datatransfer.pdf.PDFImportAssistant;
import name.abuchen.portfolio.datatransfer.pdf.TradeRepublicPDFExtractor;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.pdfbox3.PDFBox3Adapter;

class HeadlessPdfExtractionTest
{
    @Test
    void guardedRegistryMatchesPpAndContainsAllRepresentativeBanks()
    {
        var registry = HeadlessPdfExtraction.registry(new Client());
        assertThat(registry.size()).isGreaterThan(100);
        assertThat(registry).anyMatch(e -> e instanceof TradeRepublicPDFExtractor)
                        .anyMatch(e -> e instanceof INGDiBaPDFExtractor)
                        .anyMatch(e -> e instanceof ComdirectPDFExtractor);
        var assistant = new PDFImportAssistant(new Client(), List.of());
        assertThat(assistant.run(new org.eclipse.core.runtime.NullProgressMonitor(), new HashMap<>())).isEmpty();
    }

    @Test
    void bothOriginalPdfParsersCanReadOnTheSameClasspath(@TempDir Path directory) throws Exception
    {
        File file = directory.resolve("plain.pdf").toFile();
        try (var document = new PDDocument())
        {
            var page = new PDPage();
            document.addPage(page);
            try (var output = new PDPageContentStream(document, page))
            {
                output.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                output.beginText();
                output.newLineAtOffset(40, 740);
                output.showText("Sample text");
                output.endText();
            }
            document.save(file);
        }

        assertThat(LegacyPdfText.read(file)).contains("Sample text");
        assertThat(new PDFBox3Adapter().convertToText(file)).contains("Sample text");
        var errors = new HashMap<File, List<Exception>>();
        assertThat(HeadlessPdfExtraction.extract(new Client(), List.of(file), errors)).isEmpty();
        assertThat(errors).containsKey(file);
    }
}
