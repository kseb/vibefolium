package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import name.abuchen.portfolio.headless.ApiDtos.CsvColumnMapping;
import name.abuchen.portfolio.headless.ApiDtos.CsvMappingRequest;

class PortfolioWorkflowSmokeTest
{
    @TempDir
    private Path tempDirectory;

    @Test
    void loadsPreviewsConfirmsSavesAndReloadsCsvImport() throws Exception
    {
        Path fixture = Path.of(getClass().getResource("/client69.xml").toURI()); //$NON-NLS-1$
        Files.copy(fixture, tempDirectory.resolve("workflow.xml")); //$NON-NLS-1$

        var documents = new PortfolioDocumentService(new PortfolioProperties(tempDirectory.toString(), null));
        String documentId = documents.listDocuments().getFirst().id();
        var client = documents.getClient(documentId);
        int transactionCount = client.getAllTransactions().size();
        assertThat(documents.getPortfolioService(documentId).getOverview()).isNotNull();

        var account = client.getAccounts().getFirst();
        String csv = "Date;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-12;DEPOSIT;123.45;" + account.getCurrencyCode() //$NON-NLS-1$
                        + ";Architecture checkpoint smoke import\n"; //$NON-NLS-1$
        var upload = new MockMultipartFile("file", "smoke.csv", "text/csv", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        csv.getBytes(StandardCharsets.UTF_8));
        var imports = new CsvImportService(documents);
        var initial = imports.upload(documentId, upload);
        assertThat(initial.items()).singleElement()
                        .satisfies(item -> assertThat(item.status()).isEqualTo("ERROR")); //$NON-NLS-1$

        List<CsvColumnMapping> mappings = List.of(new CsvColumnMapping(0, "date", null, List.of()), //$NON-NLS-1$
                        new CsvColumnMapping(1, "type", null, List.of()), //$NON-NLS-1$
                        new CsvColumnMapping(2, "value", ".", List.of()), //$NON-NLS-1$ //$NON-NLS-2$
                        new CsvColumnMapping(3, "currency", null, List.of()), //$NON-NLS-1$
                        new CsvColumnMapping(4, "note", null, List.of())); //$NON-NLS-1$
        var preview = imports.updateMapping(documentId, initial.importSessionId(),
                        new CsvMappingRequest("account-transaction", ";", BigDecimal.ZERO, mappings, //$NON-NLS-1$ //$NON-NLS-2$
                                        account.getUUID(), null));
        assertThat(preview.errorCount()).isZero();
        assertThat(preview.validItemCount()).isOne();
        assertThat(client.getAllTransactions()).hasSize(transactionCount);

        var imported = imports.confirm(documentId, preview.importSessionId());
        assertThat(imported.imported()).isOne();
        assertThat(documents.getDocument(documentId).dirty()).isTrue();
        assertThat(client.getAllTransactions()).hasSize(transactionCount + 1);

        assertThat(documents.save(documentId).saved()).isTrue();
        assertThat(documents.getDocument(documentId).dirty()).isFalse();

        var restarted = new PortfolioDocumentService(new PortfolioProperties(tempDirectory.toString(), null));
        assertThat(restarted.getClient(documentId).getAllTransactions()).hasSize(transactionCount + 1);
        assertThat(restarted.getPortfolioService(documentId).getOverview()).isNotNull();
    }
}
