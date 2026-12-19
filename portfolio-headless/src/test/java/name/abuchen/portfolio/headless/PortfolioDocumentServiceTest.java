package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.util.unit.DataSize;

import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;
import name.abuchen.portfolio.model.ClientFileType;

class PortfolioDocumentServiceTest
{
    @TempDir
    private Path tempDirectory;

    @Test
    void discoversOneDocumentWithoutLoadingIt() throws Exception
    {
        copyFixture("/client69.xml", "main.xml");

        var documents = service();
        var metadata = documents.listDocuments();

        assertThat(metadata).singleElement().satisfies(document -> {
            assertThat(document.name()).isEqualTo("main");
            assertThat(document.fileName()).isEqualTo("main.xml");
            assertThat(document.state()).isEqualTo("AVAILABLE");
            assertThat(document.loaded()).isFalse();
            assertThat(document.passwordRequired()).isFalse();
        });
    }

    @Test
    void discoversMultipleSupportedDirectFilesAndIgnoresEverythingElse() throws Exception
    {
        copyFixture("/client69.xml", "first.xml");
        copyFixture("/client69.binary+pwd.portfolio", "second.portfolio");
        Files.writeString(tempDirectory.resolve("notes.txt"), "not a portfolio");
        Path nested = Files.createDirectory(tempDirectory.resolve("nested"));
        Files.copy(Path.of(getClass().getResource("/client69.xml").toURI()), nested.resolve("nested.xml"));

        assertThat(service().listDocuments()).extracting(ApiDtos.PortfolioDocumentInfo::fileName)
                        .containsExactly("first.xml", "second.portfolio");
    }

    @Test
    void generatesStableOpaqueIdsFromFileNames() throws Exception
    {
        copyFixture("/client69.xml", "stable.xml");

        String first = service().listDocuments().getFirst().id();
        String second = service().listDocuments().getFirst().id();

        assertThat(first).isEqualTo(second).isEqualTo(PortfolioDocumentService.stableId("stable.xml"));
        assertThat(first).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(first).doesNotContain("stable").doesNotContain("/");
    }

    @Test
    void uploadsValidDocumentAndRegistersLoadedClientImmediately() throws Exception
    {
        byte[] content = fixtureBytes("/client69.xml");
        var documents = service();

        var result = documents.upload(upload("imported.xml", content));

        assertThat(result.document().fileName()).isEqualTo("imported.xml");
        assertThat(result.document().state()).isEqualTo("LOADED");
        assertThat(result.document().loaded()).isTrue();
        assertThat(result.validation().baseCurrency()).isEqualTo("EUR");
        assertThat(result.validation().accountCount()).isEqualTo(documents.getClient(result.document().id())
                        .getAccounts().size());
        assertThat(result.validation().portfolioCount()).isEqualTo(documents.getClient(result.document().id())
                        .getPortfolios().size());
        assertThat(result.validation().securityCount()).isEqualTo(documents.getClient(result.document().id())
                        .getSecurities().size());
        assertThat(result.validation().taxonomyCount()).isEqualTo(documents.getClient(result.document().id())
                        .getTaxonomies().size());
        assertThat(documents.listDocuments()).extracting(ApiDtos.PortfolioDocumentInfo::fileName)
                        .containsExactly("imported.xml");
        assertThat(Files.readAllBytes(tempDirectory.resolve("imported.xml"))).isEqualTo(content);
    }

    @Test
    void rejectsInvalidPortfolioFilesAndLeavesNoManagedOrTemporaryFile() throws Exception
    {
        byte[] fixture = fixtureBytes("/client69.xml");
        byte[] truncated = java.util.Arrays.copyOf(fixture, fixture.length / 2);
        ByteArrayOutputStream unrelatedZip = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(unrelatedZip))
        {
            zip.putNextEntry(new ZipEntry("notes.txt"));
            zip.write("not a portfolio".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
        }

        var documents = service();
        var invalid = List.of(upload("random.xml", "random text".getBytes()),
                        upload("arbitrary.xml", "<anything/>".getBytes()),
                        upload("unrelated.zip", unrelatedZip.toByteArray()), upload("truncated.xml", truncated));

        for (MockMultipartFile file : invalid)
            assertThatThrownBy(() -> documents.upload(file)).isInstanceOfSatisfying(DocumentUploadException.class,
                            exception -> assertThat(exception.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));

        try (var files = Files.list(tempDirectory))
        {
            assertThat(files).isEmpty();
        }
        assertThat(documents.listDocuments()).isEmpty();
    }

    @Test
    void rejectsUnsafeAndUnsupportedUploadFileNames()
    {
        var documents = service();
        byte[] content = "anything".getBytes();

        for (String name : List.of("../escape.xml", "/tmp/absolute.xml", "folder\\escape.xml", ".hidden.xml",
                        "name:stream.xml", "unsupported.txt"))
            assertThatThrownBy(() -> documents.upload(upload(name, content)))
                            .isInstanceOfSatisfying(DocumentUploadException.class,
                                            exception -> assertThat(exception.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void neverOverwritesExistingFilename() throws Exception
    {
        Path existing = copyFixture("/client69.xml", "existing.xml");
        byte[] before = Files.readAllBytes(existing);
        var documents = service();

        assertThatThrownBy(() -> documents.upload(upload("existing.xml", fixtureBytes("/client69.xml"))))
                        .isInstanceOfSatisfying(DocumentUploadException.class,
                                        exception -> assertThat(exception.getStatus()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(Files.readAllBytes(existing)).isEqualTo(before);
    }

    @Test
    void rejectsOversizedUploadBeforeCreatingAFile() throws Exception
    {
        var properties = new PortfolioProperties(tempDirectory.toString(), DataSize.ofBytes(10));
        var documents = new PortfolioDocumentService(properties);

        assertThatThrownBy(() -> documents.upload(upload("large.xml", new byte[11])))
                        .isInstanceOfSatisfying(DocumentUploadException.class,
                                        exception -> assertThat(exception.getStatus())
                                                        .isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE));
        try (var files = Files.list(tempDirectory))
        {
            assertThat(files).isEmpty();
        }
    }

    @Test
    void rejectsEncryptedUploadAsPasswordRequired() throws Exception
    {
        var documents = service();

        assertThatThrownBy(() -> documents.upload(
                        upload("encrypted.portfolio", fixtureBytes("/client69.binary+pwd.portfolio"))))
                                        .isInstanceOfSatisfying(DocumentUploadException.class,
                                                        exception -> assertThat(exception.getStatus())
                                                                        .isEqualTo(HttpStatus.LOCKED));
        assertThat(documents.listDocuments()).isEmpty();
        assertThat(Files.exists(tempDirectory.resolve("encrypted.portfolio"))).isFalse();
    }

    @Test
    void uploadKeepsExistingLoadedDirtyDocumentIsolated() throws Exception
    {
        copyFixture("/client69.xml", "first.xml");
        var documents = service();
        String first = PortfolioDocumentService.stableId("first.xml");
        Client loaded = documents.getClient(first);
        documents.markDirty(first, "MARKET_QUOTES");

        var uploaded = documents.upload(upload("second.xml", fixtureBytes("/client69.xml")));

        assertThat(documents.getClient(first)).isSameAs(loaded);
        assertThat(documents.getDocument(first).dirty()).isTrue();
        assertThat(documents.getDocument(first).dirtyReason()).isEqualTo("MARKET_QUOTES");
        assertThat(uploaded.document().id()).isNotEqualTo(first);
        assertThat(documents.listDocuments()).hasSize(2);
    }

    @Test
    void allowsExactContentUnderDifferentUserChosenFilename() throws Exception
    {
        byte[] content = fixtureBytes("/client69.xml");
        var documents = service();

        documents.upload(upload("copy-one.xml", content));
        documents.upload(upload("copy-two.xml", content));

        assertThat(documents.listDocuments()).extracting(ApiDtos.PortfolioDocumentInfo::fileName)
                        .containsExactly("copy-one.xml", "copy-two.xml");
    }

    @Test
    void lazilyLoadsOnceAndCachesTheClient() throws Exception
    {
        copyFixture("/client69.xml", "lazy.xml");
        var documents = service();
        String id = documents.listDocuments().getFirst().id();

        assertThat(documents.getDocument(id).state()).isEqualTo("AVAILABLE");
        var first = documents.getClient(id);
        var second = documents.getClient(id);

        assertThat(first).isSameAs(second);
        assertThat(first.getFileVersionAfterRead()).isEqualTo(69);
        assertThat(documents.getDocument(id).state()).isEqualTo("LOADED");
    }

    @Test
    void isolatesCorruptDocumentFromValidDocument() throws Exception
    {
        copyFixture("/client69.xml", "valid.xml");
        Files.writeString(tempDirectory.resolve("corrupt.xml"), "not a Portfolio Performance document");
        var documents = service();
        var metadata = documents.listDocuments();
        String corruptId = metadata.stream().filter(document -> document.fileName().equals("corrupt.xml"))
                        .findFirst().orElseThrow().id();
        String validId = metadata.stream().filter(document -> document.fileName().equals("valid.xml"))
                        .findFirst().orElseThrow().id();

        assertThatThrownBy(() -> documents.getClient(corruptId)).isInstanceOf(DocumentAccessException.class)
                        .hasMessage("Unable to load Portfolio Performance document");
        assertThat(documents.getDocument(corruptId).state()).isEqualTo("LOAD_ERROR");
        assertThat(documents.getClient(validId).getFileVersionAfterRead()).isEqualTo(69);
    }

    @Test
    void exposesPasswordRequiredWithoutAffectingOtherDocuments() throws Exception
    {
        copyFixture("/client69.binary+pwd.portfolio", "encrypted.portfolio");
        copyFixture("/client69.xml", "valid.xml");
        var documents = service();
        var encrypted = documents.listDocuments().stream().filter(ApiDtos.PortfolioDocumentInfo::passwordRequired)
                        .findFirst().orElseThrow();

        assertThat(encrypted.state()).isEqualTo("PASSWORD_REQUIRED");
        assertThatThrownBy(() -> documents.getClient(encrypted.id())).isInstanceOf(DocumentAccessException.class)
                        .hasMessage("Portfolio document requires a password");
        assertThat(documents.getClient(PortfolioDocumentService.stableId("valid.xml"))).isNotNull();
    }

    @Test
    void rejectsSavingEncryptedDocumentWithoutTouchingIt() throws Exception
    {
        Path file = copyFixture("/client69.binary+pwd.portfolio", "encrypted.portfolio");
        byte[] original = Files.readAllBytes(file);
        var documents = service();
        String id = documents.listDocuments().getFirst().id();

        assertThatThrownBy(() -> documents.save(id)).isInstanceOfSatisfying(DocumentOperationException.class,
                        exception -> assertThat(exception.getStatus()).isEqualTo(HttpStatus.LOCKED));
        assertThat(Files.readAllBytes(file)).isEqualTo(original);
        assertThat(Files.exists(tempDirectory.resolve("encrypted.portfolio.bak"))).isFalse();
    }

    @Test
    void invalidatesCachedClientWhenFileTimestampChanges() throws Exception
    {
        Path file = copyFixture("/client69.xml", "changing.xml");
        var documents = service();
        String id = documents.listDocuments().getFirst().id();
        var first = documents.getClient(id);

        Files.setLastModifiedTime(file, FileTime.fromMillis(Files.getLastModifiedTime(file).toMillis() + 2_000));
        var second = documents.getClient(id);

        assertThat(second).isNotSameAs(first);
        assertThat(documents.getDocument(id).state()).isEqualTo("LOADED");
    }

    @Test
    void savesDirtyDocumentSafelyAndCreatesOneRotatingBackup() throws Exception
    {
        Path file = copyFixture("/client69.xml", "saving.xml");
        byte[] original = Files.readAllBytes(file);
        var documents = service();
        String id = documents.listDocuments().getFirst().id();
        documents.getClient(id);
        documents.markDirty(id, "MARKET_QUOTES");

        var dirty = documents.getDocument(id);
        assertThat(dirty.dirty()).isTrue();
        assertThat(dirty.dirtyReason()).isEqualTo("MARKET_QUOTES");

        var result = documents.save(id);

        assertThat(result.saved()).isTrue();
        assertThat(result.backupCreated()).isTrue();
        assertThat(result.backupFileName()).isEqualTo("saving.xml.bak");
        assertThat(Files.readAllBytes(tempDirectory.resolve("saving.xml.bak"))).isEqualTo(original);
        assertThat(ClientFactory.load(file.toFile(), null, new NullProgressMonitor())).isNotNull();
        assertThat(documents.getDocument(id).dirty()).isFalse();
        assertThat(documents.getDocument(id).lastSavedAt()).isNotNull();
        assertThat(service().listDocuments()).extracting(ApiDtos.PortfolioDocumentInfo::fileName)
                        .containsExactly("saving.xml");
    }

    @Test
    void doesNotWriteCleanDocument() throws Exception
    {
        copyFixture("/client69.xml", "clean.xml");
        var documents = service();
        String id = documents.listDocuments().getFirst().id();

        assertThat(documents.save(id).saved()).isFalse();
        assertThat(Files.exists(tempDirectory.resolve("clean.xml.bak"))).isFalse();
    }

    @Test
    void preservesExistingPortfolioPerformanceFileFormat() throws Exception
    {
        Path fixture = Path.of(getClass().getResource("/client69.xml").toURI());
        var formats = List.of(ClientFileType.XML, ClientFileType.XML_ID, ClientFileType.XML_ZIP,
                        ClientFileType.BINARY);
        var signatures = new HashMap<String, String>();
        for (int index = 0; index < formats.size(); index++)
        {
            ClientFileType format = formats.get(index);
            Client client = ClientFactory.load(fixture.toFile(), null, new NullProgressMonitor());
            Path target = tempDirectory.resolve("format-" + index + "." + format.getExtension());
            ClientFactory.saveAs(client, target.toFile(), null, EnumSet.copyOf(format.getFlags()));
            signatures.put(target.getFileName().toString(), formatSignature(target));
        }

        var documents = service();
        for (int index = 0; index < formats.size(); index++)
        {
            ClientFileType format = formats.get(index);
            String fileName = "format-" + index + "." + format.getExtension();
            String id = PortfolioDocumentService.stableId(fileName);
            documents.getClient(id);
            documents.markDirty(id, "MARKET_QUOTES");
            documents.save(id);

            Path savedFile = tempDirectory.resolve(fileName);
            assertThat(ClientFactory.load(savedFile.toFile(), null, new NullProgressMonitor())).isNotNull();
            assertThat(formatSignature(savedFile)).isEqualTo(signatures.get(fileName));
            assertThat(Files.exists(tempDirectory.resolve(fileName + ".bak"))).isTrue();
        }
    }

    @Test
    void detectsExternalModificationBeforeSavingAndKeepsDirtyState() throws Exception
    {
        Path file = copyFixture("/client69.xml", "conflict.xml");
        var documents = service();
        String id = documents.listDocuments().getFirst().id();
        documents.getClient(id);
        documents.markDirty(id, "MARKET_QUOTES");
        Files.setLastModifiedTime(file, FileTime.fromMillis(Files.getLastModifiedTime(file).toMillis() + 2_000));

        assertThatThrownBy(() -> documents.save(id)).isInstanceOfSatisfying(DocumentOperationException.class,
                        exception -> assertThat(exception.getStatus()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(documents.getDocument(id).dirty()).isTrue();
        assertThat(Files.exists(tempDirectory.resolve("conflict.xml.bak"))).isFalse();
    }

    @Test
    void rejectsDirtyReloadUnlessDiscardWasConfirmed() throws Exception
    {
        copyFixture("/client69.xml", "reload.xml");
        var documents = service();
        String id = documents.listDocuments().getFirst().id();
        Client first = documents.getClient(id);
        documents.markDirty(id, "MARKET_QUOTES");

        assertThatThrownBy(() -> documents.reload(id, false)).isInstanceOfSatisfying(
                        DocumentOperationException.class,
                        exception -> assertThat(exception.getStatus()).isEqualTo(HttpStatus.CONFLICT));

        var metadata = documents.reload(id, true);
        assertThat(metadata.dirty()).isFalse();
        assertThat(documents.getClient(id)).isNotSameAs(first);
    }

    @Test
    void failedTemporaryValidationLeavesOriginalAndDirtyModelUntouched() throws Exception
    {
        Path file = copyFixture("/client69.xml", "failure.xml");
        byte[] original = Files.readAllBytes(file);
        var io = new FactoryDocumentIO()
        {
            @Override
            public Client load(Path path) throws IOException
            {
                if (path.getFileName().toString().contains(".save-"))
                    throw new IOException("simulated validation failure");
                return super.load(path);
            }
        };
        var documents = new PortfolioDocumentService(new PortfolioProperties(tempDirectory.toString(), null), io,
                        PortfolioDocumentServiceTest::replace);
        String id = documents.listDocuments().getFirst().id();
        documents.getClient(id);
        documents.markDirty(id, "MARKET_QUOTES");

        assertThatThrownBy(() -> documents.save(id)).isInstanceOfSatisfying(DocumentOperationException.class,
                        exception -> assertThat(exception.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
        assertThat(Files.readAllBytes(file)).isEqualTo(original);
        assertThat(Files.exists(tempDirectory.resolve("failure.xml.bak"))).isFalse();
        assertThat(documents.getDocument(id).dirty()).isTrue();
    }

    @Test
    void writesOneBackupAndOneReplacementWhenSaveAttemptsOverlap() throws Exception
    {
        copyFixture("/client69.xml", "concurrent.xml");
        AtomicInteger replacements = new AtomicInteger();
        CountDownLatch saving = new CountDownLatch(1);
        CountDownLatch continueSave = new CountDownLatch(1);
        var io = new FactoryDocumentIO()
        {
            @Override
            public void save(Client client, Path path) throws IOException
            {
                saving.countDown();
                try
                {
                    if (!continueSave.await(5, TimeUnit.SECONDS))
                        throw new IOException("timed out waiting in concurrent test");
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
                super.save(client, path);
            }
        };
        var documents = new PortfolioDocumentService(new PortfolioProperties(tempDirectory.toString(), null),
                        io, (source, target) -> {
                            replacements.incrementAndGet();
                            replace(source, target);
                        });
        String id = documents.listDocuments().getFirst().id();
        documents.getClient(id);
        documents.markDirty(id, "MARKET_QUOTES");

        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2))
        {
            var first = executor.submit(() -> documents.save(id));
            assertThat(saving.await(5, TimeUnit.SECONDS)).isTrue();
            var second = executor.submit(() -> documents.save(id));
            continueSave.countDown();
            assertThat(first.get().saved()).isTrue();
            try
            {
                assertThat(second.get().saved()).isFalse();
            }
            catch (ExecutionException e)
            {
                assertThat(e.getCause()).isInstanceOfSatisfying(DocumentOperationException.class,
                                exception -> assertThat(exception.getStatus()).isEqualTo(HttpStatus.CONFLICT));
            }
        }
        assertThat(replacements).hasValue(2);
        assertThat(ClientFactory.load(tempDirectory.resolve("concurrent.xml").toFile(), null,
                        new NullProgressMonitor())).isNotNull();
    }

    @Test
    void keepsDifferentDocumentsIsolatedWhileSaving() throws Exception
    {
        copyFixture("/client69.xml", "first.xml");
        copyFixture("/client69.xml", "second.xml");
        var documents = service();
        String first = PortfolioDocumentService.stableId("first.xml");
        String second = PortfolioDocumentService.stableId("second.xml");
        documents.getClient(first);
        documents.getClient(second);
        documents.markDirty(first, "MARKET_QUOTES");

        documents.save(first);

        assertThat(documents.getDocument(first).dirty()).isFalse();
        assertThat(documents.getDocument(second).lastSavedAt()).isNull();
        assertThat(Files.exists(tempDirectory.resolve("first.xml.bak"))).isTrue();
        assertThat(Files.exists(tempDirectory.resolve("second.xml.bak"))).isFalse();
    }

    @Test
    void rejectsUnknownAndPathLikeIds() throws Exception
    {
        copyFixture("/client69.xml", "valid.xml");
        var documents = service();

        assertThatThrownBy(() -> documents.getClient("missing")).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> documents.getClient("../valid.xml")).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> documents.getClient("%2e%2e%2fvalid.xml"))
                        .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void validatesDataDirectoryConfiguration()
    {
        assertThatThrownBy(() -> new PortfolioDocumentService(new PortfolioProperties(null, null)))
                        .isInstanceOf(PortfolioLoadException.class).hasMessageContaining("portfolio.data-directory");
        assertThatThrownBy(() -> new PortfolioDocumentService(
                        new PortfolioProperties(tempDirectory.resolve("missing").toString(), null)))
                        .isInstanceOf(PortfolioLoadException.class).hasMessageContaining("does not exist");
    }

    private PortfolioDocumentService service()
    {
        return new PortfolioDocumentService(new PortfolioProperties(tempDirectory.toString(), null));
    }

    private Path copyFixture(String resource, String fileName) throws Exception
    {
        Path source = Path.of(getClass().getResource(resource).toURI());
        return Files.copy(source, tempDirectory.resolve(fileName));
    }

    private byte[] fixtureBytes(String resource) throws Exception
    {
        return Files.readAllBytes(Path.of(getClass().getResource(resource).toURI()));
    }

    private static MockMultipartFile upload(String name, byte[] content)
    {
        return new MockMultipartFile("file", name, "application/octet-stream", content);
    }

    private static void replace(Path source, Path target) throws IOException
    {
        Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
    }

    private static String formatSignature(Path file) throws IOException
    {
        byte[] prefix = Files.readAllBytes(file);
        if (prefix.length >= 2 && prefix[0] == 'P' && prefix[1] == 'K')
        {
            try (var input = new ZipInputStream(Files.newInputStream(file)))
            {
                var entry = input.getNextEntry();
                return "ZIP:" + (entry != null ? entry.getName() : "EMPTY");
            }
        }
        String xml = new String(prefix, 0, Math.min(prefix.length, 512), java.nio.charset.StandardCharsets.UTF_8);
        return xml.contains("<client id=") ? "XML_ID" : "XML";
    }

    private static class FactoryDocumentIO implements PortfolioDocumentService.DocumentIO
    {
        @Override
        public boolean isEncrypted(Path path)
        {
            return ClientFactory.isEncrypted(path.toFile());
        }

        @Override
        public Client load(Path path) throws IOException
        {
            return ClientFactory.load(path.toFile(), null, new NullProgressMonitor());
        }

        @Override
        public void save(Client client, Path path) throws IOException
        {
            ClientFactory.save(client, path.toFile());
        }
    }
}
