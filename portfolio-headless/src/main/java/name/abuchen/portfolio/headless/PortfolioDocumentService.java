package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import name.abuchen.portfolio.headless.ApiDtos.DocumentSaveResult;
import name.abuchen.portfolio.headless.ApiDtos.DocumentUploadResult;
import name.abuchen.portfolio.headless.ApiDtos.DocumentUploadSummary;
import name.abuchen.portfolio.headless.ApiDtos.PortfolioDocumentInfo;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;

public class PortfolioDocumentService
{
    private static final Logger LOG = LoggerFactory.getLogger(PortfolioDocumentService.class);

    public enum State
    {
        AVAILABLE, LOADED, PASSWORD_REQUIRED, LOAD_ERROR
    }

    interface DocumentIO
    {
        boolean isEncrypted(Path path);

        Client load(Path path) throws IOException;

        void save(Client client, Path path) throws IOException;
    }

    interface FileReplacement
    {
        void replace(Path source, Path target) throws IOException;
    }

    private static final List<String> SUPPORTED_EXTENSIONS = List.of(".xml", ".portfolio", ".zip"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private final Map<String, DocumentEntry> documents = new ConcurrentHashMap<>();
    private final Path dataDirectory;
    private final long maxUploadBytes;
    private final DocumentIO io;
    private final FileReplacement replacement;

    @Autowired
    public PortfolioDocumentService(PortfolioProperties properties)
    {
        this(properties, new PortfolioDocumentIO(), new AtomicFileReplacement());
    }

    PortfolioDocumentService(PortfolioProperties properties, DocumentIO io, FileReplacement replacement)
    {
        configureHeadlessPlatform();
        this.dataDirectory = validateDirectory(properties.dataDirectory());
        this.maxUploadBytes = properties.maxUploadBytes();
        this.io = io;
        this.replacement = replacement;
        try (var files = Files.list(dataDirectory))
        {
            files.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                            .filter(Files::isReadable).filter(PortfolioDocumentService::isSupported)
                            .map(path -> new DocumentEntry(path, io, replacement))
                            .forEach(entry -> documents.put(entry.id(), entry));
        }
        catch (IOException e)
        {
            throw new PortfolioLoadException("Unable to read portfolio data directory", e); //$NON-NLS-1$
        }
    }

    private static void configureHeadlessPlatform()
    {
        if (System.getProperty("osgi.os") != null) //$NON-NLS-1$
            return;

        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT); //$NON-NLS-1$ //$NON-NLS-2$
        String eclipseOS = osName.contains("mac") ? "macosx" //$NON-NLS-1$ //$NON-NLS-2$
                        : osName.contains("win") ? "win32" : "linux"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        System.setProperty("osgi.os", eclipseOS); //$NON-NLS-1$
    }

    public List<PortfolioDocumentInfo> listDocuments()
    {
        return documents.values().stream().map(DocumentEntry::metadata)
                        .sorted(Comparator.comparing(PortfolioDocumentInfo::name, String.CASE_INSENSITIVE_ORDER)
                                        .thenComparing(PortfolioDocumentInfo::fileName))
                        .toList();
    }

    public PortfolioDocumentInfo getDocument(String id)
    {
        return find(id).metadata();
    }

    public Client getClient(String id)
    {
        return find(id).client();
    }

    /**
     * Serializes a model operation with save and reload for one document. The
     * returned client must not escape into asynchronous work.
     */
    public <T> T withClientLock(String id, Function<Client, T> operation)
    {
        return find(id).withClientLock(operation);
    }

    public PortfolioService getPortfolioService(String id)
    {
        return new PortfolioService(getClient(id));
    }

    public void markDirty(String id, String reason)
    {
        find(id).markDirty(reason);
    }

    public DocumentSaveResult save(String id)
    {
        return find(id).save();
    }

    public PortfolioDocumentInfo reload(String id, boolean discardChanges)
    {
        return find(id).reload(discardChanges);
    }

    public synchronized DocumentUploadResult upload(MultipartFile upload)
    {
        if (upload == null || upload.isEmpty())
            throw uploadError(HttpStatus.BAD_REQUEST, "Select a non-empty Portfolio Performance file"); //$NON-NLS-1$

        String fileName = validateUploadFileName(upload.getOriginalFilename());
        Path destination = dataDirectory.resolve(fileName).normalize();
        if (!destination.getParent().equals(dataDirectory))
            throw uploadError(HttpStatus.BAD_REQUEST, "Invalid upload filename"); //$NON-NLS-1$
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS))
            throw uploadError(HttpStatus.CONFLICT, "A managed document with this filename already exists"); //$NON-NLS-1$
        if (upload.getSize() > maxUploadBytes)
            throw uploadError(HttpStatus.PAYLOAD_TOO_LARGE, "Portfolio Performance file exceeds the upload limit"); //$NON-NLS-1$

        Path temporary = null;
        try
        {
            temporary = Files.createTempFile(dataDirectory, ".upload-", extension(fileName)); //$NON-NLS-1$
            streamUpload(upload, temporary);

            if (io.isEncrypted(temporary))
                throw uploadError(HttpStatus.LOCKED,
                                "Encrypted Portfolio Performance files require password support and cannot be uploaded yet"); //$NON-NLS-1$

            Client client = io.load(temporary);
            DocumentUploadSummary summary = validateUploadedClient(client);
            publishNewFile(temporary, destination);
            temporary = null;

            var entry = new DocumentEntry(destination, io, replacement);
            entry.registerLoaded(client);
            documents.put(entry.id(), entry);
            return new DocumentUploadResult(entry.metadata(), summary);
        }
        catch (DocumentUploadException e)
        {
            throw e;
        }
        catch (FileAlreadyExistsException e)
        {
            throw uploadError(HttpStatus.CONFLICT, "A managed document with this filename already exists"); //$NON-NLS-1$
        }
        catch (IOException | RuntimeException e)
        {
            LOG.warn("Rejected Portfolio Performance upload {}", fileName, e); //$NON-NLS-1$
            throw uploadError(HttpStatus.UNPROCESSABLE_ENTITY,
                            "The uploaded file is not a valid supported Portfolio Performance document"); //$NON-NLS-1$
        }
        finally
        {
            deleteTemporary(temporary);
        }
    }

    private void streamUpload(MultipartFile upload, Path temporary) throws IOException
    {
        long total = 0;
        byte[] buffer = new byte[64 * 1024];
        try (InputStream input = upload.getInputStream(); var output = Files.newOutputStream(temporary))
        {
            int read;
            while ((read = input.read(buffer)) >= 0)
            {
                total += read;
                if (total > maxUploadBytes)
                    throw uploadError(HttpStatus.PAYLOAD_TOO_LARGE,
                                    "Portfolio Performance file exceeds the upload limit"); //$NON-NLS-1$
                output.write(buffer, 0, read);
            }
        }
    }

    private static DocumentUploadSummary validateUploadedClient(Client client)
    {
        if (client == null || client.getAccounts() == null || client.getPortfolios() == null
                        || client.getSecurities() == null || client.getTaxonomies() == null)
            throw uploadError(HttpStatus.UNPROCESSABLE_ENTITY,
                            "The uploaded Portfolio Performance document has an invalid model"); //$NON-NLS-1$
        return new DocumentUploadSummary(client.getBaseCurrency(), client.getAccounts().size(),
                        client.getPortfolios().size(), client.getSecurities().size(), client.getTaxonomies().size());
    }

    private static void publishNewFile(Path temporary, Path destination) throws IOException
    {
        try
        {
            Files.createLink(destination, temporary);
            try
            {
                Files.deleteIfExists(temporary);
            }
            catch (IOException e)
            {
                LOG.warn("Unable to remove published upload staging link {}", temporary.getFileName(), e); //$NON-NLS-1$
            }
        }
        catch (UnsupportedOperationException e)
        {
            Files.move(temporary, destination);
        }
    }

    private static String validateUploadFileName(String original)
    {
        if (original == null || original.isBlank() || original.equals(".") || original.equals("..") //$NON-NLS-1$ //$NON-NLS-2$
                        || original.startsWith(".") || original.length() > 200 || original.contains("/") //$NON-NLS-1$ //$NON-NLS-2$
                        || original.contains("\\") || original.contains(":") || original.endsWith(".") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        || original.endsWith(" ") || original.chars().anyMatch(Character::isISOControl)) //$NON-NLS-1$
            throw uploadError(HttpStatus.BAD_REQUEST, "Invalid upload filename"); //$NON-NLS-1$
        if (!isSupportedFileName(original))
            throw uploadError(HttpStatus.BAD_REQUEST,
                            "Supported filename extensions are .xml, .zip, and .portfolio"); //$NON-NLS-1$
        return original;
    }

    private static DocumentUploadException uploadError(HttpStatus status, String message)
    {
        return new DocumentUploadException(status, message);
    }

    private static void deleteTemporary(Path file)
    {
        if (file == null)
            return;
        try
        {
            Files.deleteIfExists(file);
        }
        catch (IOException e)
        {
            LOG.warn("Unable to remove temporary upload file {}", file.getFileName(), e); //$NON-NLS-1$
        }
    }

    private DocumentEntry find(String id)
    {
        DocumentEntry entry = documents.get(id);
        if (entry == null)
            throw new ResourceNotFoundException("Portfolio document not found: " + id); //$NON-NLS-1$
        return entry;
    }

    private static Path validateDirectory(String configuredDirectory)
    {
        if (configuredDirectory == null || configuredDirectory.isBlank())
            throw new PortfolioLoadException("Property 'portfolio.data-directory' must be configured"); //$NON-NLS-1$

        final Path directory;
        try
        {
            directory = Path.of(configuredDirectory).toAbsolutePath().normalize();
        }
        catch (RuntimeException e)
        {
            throw new PortfolioLoadException("Invalid portfolio data directory", e); //$NON-NLS-1$
        }

        if (!Files.isDirectory(directory) || !Files.isReadable(directory))
            throw new PortfolioLoadException("Portfolio data directory does not exist or is not readable"); //$NON-NLS-1$
        return directory;
    }

    private static boolean isSupported(Path path)
    {
        return isSupportedFileName(path.getFileName().toString());
    }

    private static boolean isSupportedFileName(String name)
    {
        String fileName = name.toLowerCase(Locale.ROOT);
        return !fileName.endsWith(".bak") && SUPPORTED_EXTENSIONS.stream().anyMatch(fileName::endsWith); //$NON-NLS-1$
    }

    static String stableId(String fileName)
    {
        try
        {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(fileName.getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
            return HexFormat.of().formatHex(digest);
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new IllegalStateException(e);
        }
    }

    private static String displayName(String fileName)
    {
        int extension = fileName.lastIndexOf('.');
        return extension > 0 ? fileName.substring(0, extension) : fileName;
    }

    private static String extension(String fileName)
    {
        int extension = fileName.lastIndexOf('.');
        return extension >= 0 ? fileName.substring(extension) : ".tmp"; //$NON-NLS-1$
    }

    private static final class DocumentEntry
    {
        private final String id;
        private final Path path;
        private final String fileName;
        private final String name;
        private final DocumentIO io;
        private final FileReplacement replacement;

        private boolean encrypted;
        private FileStamp loadedStamp;
        private Instant lastModifiedOnDisk;
        private Instant lastLoadedAt;
        private Instant lastSavedAt;
        private Instant dirtySince;
        private String dirtyReason;
        private State state;
        private Client client;
        private String error;
        private boolean saveInProgress;

        private DocumentEntry(Path path, DocumentIO io, FileReplacement replacement)
        {
            this.path = path;
            this.fileName = path.getFileName().toString();
            this.name = displayName(fileName);
            this.id = stableId(fileName);
            this.io = io;
            this.replacement = replacement;
            this.encrypted = io.isEncrypted(path);
            this.loadedStamp = readStamp();
            this.lastModifiedOnDisk = loadedStamp.modified();
            this.state = encrypted ? State.PASSWORD_REQUIRED : State.AVAILABLE;
        }

        private String id()
        {
            return id;
        }

        private synchronized PortfolioDocumentInfo metadata()
        {
            refreshIfChanged();
            return metadataWithoutRefresh();
        }

        private PortfolioDocumentInfo metadataWithoutRefresh()
        {
            return new PortfolioDocumentInfo(id, name, fileName, state.name(), client != null,
                            state == State.PASSWORD_REQUIRED, dirtySince != null, dirtySince, dirtyReason,
                            lastLoadedAt, lastSavedAt, lastModifiedOnDisk, error);
        }

        private synchronized Client client()
        {
            refreshIfChanged();
            return loadIfNeeded();
        }

        private synchronized <T> T withClientLock(Function<Client, T> operation)
        {
            refreshIfChanged();
            return operation.apply(loadIfNeeded());
        }

        private synchronized void registerLoaded(Client loadedClient)
        {
            client = loadedClient;
            loadedStamp = readStamp();
            lastModifiedOnDisk = loadedStamp.modified();
            lastLoadedAt = Instant.now();
            state = State.LOADED;
            error = null;
        }

        private Client loadIfNeeded()
        {
            if (state == State.PASSWORD_REQUIRED)
                throw new DocumentAccessException(state, "Portfolio document requires a password"); //$NON-NLS-1$
            if (state == State.LOAD_ERROR)
                throw new DocumentAccessException(state, error);
            if (client != null)
                return client;

            try
            {
                FileStamp current = readStamp();
                client = io.load(path);
                loadedStamp = current;
                lastModifiedOnDisk = current.modified();
                lastLoadedAt = Instant.now();
                state = State.LOADED;
                error = null;
                return client;
            }
            catch (IOException | RuntimeException e)
            {
                state = State.LOAD_ERROR;
                error = "Unable to load Portfolio Performance document"; //$NON-NLS-1$
                throw new DocumentAccessException(state, error);
            }
        }

        private synchronized void markDirty(String reason)
        {
            if (client == null)
                throw new IllegalStateException("Cannot mark an unloaded document dirty"); //$NON-NLS-1$
            if (dirtySince == null)
                dirtySince = Instant.now();
            dirtyReason = reason;
        }

        private DocumentSaveResult save()
        {
            synchronized (this)
            {
                if (saveInProgress)
                    throw operation(HttpStatus.CONFLICT, "A save is already running for this document", null); //$NON-NLS-1$
                saveInProgress = true;
            }

            Path temporary = null;
            Path backupStage = null;
            boolean backupCreated = false;
            String backupFileName = fileName + ".bak"; //$NON-NLS-1$
            try
            {
                synchronized (this)
                {
                    refreshIfChanged();
                    if (encrypted)
                        throw operation(HttpStatus.LOCKED,
                                        "Encrypted documents cannot be saved until password handling is supported", null); //$NON-NLS-1$
                    Client loadedClient = loadIfNeeded();
                    if (dirtySince == null)
                        return new DocumentSaveResult(id, fileName, false, false, null, null, false, null);

                    FileStamp current = readStamp();
                    lastModifiedOnDisk = current.modified();
                    if (!current.equals(loadedStamp))
                        throw operation(HttpStatus.CONFLICT,
                                        "The Portfolio Performance file was changed outside this application. Reload it before saving.", //$NON-NLS-1$
                                        null);

                    Path directory = path.getParent();
                    temporary = Files.createTempFile(directory, "." + fileName + ".save-", extension(fileName)); //$NON-NLS-1$ //$NON-NLS-2$
                    io.save(loadedClient, temporary);
                    validate(loadedClient, temporary);

                    Path backup = path.resolveSibling(backupFileName);
                    backupStage = Files.createTempFile(directory, "." + fileName + ".backup-", ".tmp"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    Files.copy(path, backupStage, StandardCopyOption.REPLACE_EXISTING,
                                    StandardCopyOption.COPY_ATTRIBUTES);
                    replacement.replace(backupStage, backup);
                    backupStage = null;
                    backupCreated = true;

                    replacement.replace(temporary, path);
                    temporary = null;

                    loadedStamp = readStamp();
                    lastModifiedOnDisk = loadedStamp.modified();
                    lastSavedAt = Instant.now();
                    dirtySince = null;
                    dirtyReason = null;
                    error = null;
                    return new DocumentSaveResult(id, fileName, true, true, backupFileName, lastSavedAt, false, null);
                }
            }
            catch (DocumentOperationException e)
            {
                throw e;
            }
            catch (IOException | RuntimeException e)
            {
                LOG.error("Safe save failed for document {}", fileName, e); //$NON-NLS-1$
                DocumentSaveResult result;
                synchronized (this)
                {
                    String message = "Unable to save Portfolio Performance document safely"; //$NON-NLS-1$
                    result = new DocumentSaveResult(id, fileName, false, backupCreated,
                                    backupCreated ? backupFileName : null, null, dirtySince != null, message);
                }
                throw operation(HttpStatus.UNPROCESSABLE_ENTITY, result.error(), result);
            }
            finally
            {
                deleteTemporary(temporary);
                deleteTemporary(backupStage);
                synchronized (this)
                {
                    saveInProgress = false;
                }
            }
        }

        private void validate(Client expected, Path temporary) throws IOException
        {
            if (!Files.isRegularFile(temporary) || !Files.isReadable(temporary) || Files.size(temporary) == 0)
                throw new IOException("Temporary portfolio file was not written completely"); //$NON-NLS-1$
            Client validation = io.load(temporary);
            if (validation.getAccounts().size() != expected.getAccounts().size()
                            || validation.getPortfolios().size() != expected.getPortfolios().size()
                            || validation.getSecurities().size() != expected.getSecurities().size())
                throw new IOException("Temporary portfolio validation returned implausible document counts"); //$NON-NLS-1$
        }

        private synchronized PortfolioDocumentInfo reload(boolean discardChanges)
        {
            if (saveInProgress)
                throw operation(HttpStatus.CONFLICT, "A save is already running for this document", null); //$NON-NLS-1$
            if (dirtySince != null && !discardChanges)
                throw operation(HttpStatus.CONFLICT,
                                "The document has unsaved changes. Confirm discarding them before reloading.", null); //$NON-NLS-1$
            if (encrypted)
                throw operation(HttpStatus.LOCKED,
                                "Encrypted documents cannot be reloaded until password handling is supported", null); //$NON-NLS-1$

            try
            {
                Client replacementClient = io.load(path);
                FileStamp current = readStamp();
                client = replacementClient;
                loadedStamp = current;
                lastModifiedOnDisk = current.modified();
                lastLoadedAt = Instant.now();
                dirtySince = null;
                dirtyReason = null;
                state = State.LOADED;
                error = null;
                return metadataWithoutRefresh();
            }
            catch (IOException | RuntimeException e)
            {
                throw operation(HttpStatus.UNPROCESSABLE_ENTITY,
                                "Unable to reload Portfolio Performance document", null); //$NON-NLS-1$
            }
        }

        private void refreshIfChanged()
        {
            FileStamp current = readStamp();
            lastModifiedOnDisk = current.modified();
            if (current.equals(loadedStamp) || dirtySince != null)
                return;

            loadedStamp = current;
            encrypted = io.isEncrypted(path);
            client = null;
            error = null;
            state = encrypted ? State.PASSWORD_REQUIRED : State.AVAILABLE;
        }

        private FileStamp readStamp()
        {
            try
            {
                return new FileStamp(Files.getLastModifiedTime(path).toInstant(), Files.size(path));
            }
            catch (IOException e)
            {
                return new FileStamp(Instant.EPOCH, -1);
            }
        }

        private DocumentOperationException operation(HttpStatus status, String message, DocumentSaveResult result)
        {
            DocumentSaveResult safeResult = result != null ? result
                            : new DocumentSaveResult(id, fileName, false, false, null, null,
                                            dirtySince != null, message);
            return new DocumentOperationException(status, message, safeResult);
        }

        private static void deleteTemporary(Path file)
        {
            if (file == null)
                return;
            try
            {
                Files.deleteIfExists(file);
            }
            catch (IOException ignore)
            {
                // The live document and backup are unaffected. A stale hidden temp file
                // can be removed manually.
            }
        }
    }

    private record FileStamp(Instant modified, long size)
    {
    }

    private static final class PortfolioDocumentIO implements DocumentIO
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

    private static final class AtomicFileReplacement implements FileReplacement
    {
        @Override
        public void replace(Path source, Path target) throws IOException
        {
            try
            {
                Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            }
            catch (AtomicMoveNotSupportedException e)
            {
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }
}
