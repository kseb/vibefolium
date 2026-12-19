package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import name.abuchen.portfolio.datatransfer.Extractor;
import name.abuchen.portfolio.datatransfer.ImportAction;
import name.abuchen.portfolio.datatransfer.actions.InsertAction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;

@Service
class PdfImportService
{
    record FileInfo(String id, String name, boolean excluded, List<String> errors) {
    }

    record ItemInfo(String id, String fileId, String fileName, String bank, String description, String type,
                    java.time.LocalDate date, ApiDtos.MoneyValue amount, String securityName, boolean selected,
                    boolean blocking, boolean duplicate, List<String> messages) {
    }

    record Preview(String id, long dataVersion, Instant expiresAt, String accountId, String portfolioId,
                    List<FileInfo> files, List<ItemInfo> items, boolean canConfirm, List<ApiDtos.AccountInfo> accounts,
                    List<ApiDtos.PortfolioInfo> portfolios, String targetAccountId, String targetPortfolioId) {
    }

    record Update(String accountId, String portfolioId, List<String> selectedIds, List<String> excludedFiles,
                    String targetAccountId, String targetPortfolioId) {
    }

    record Result(int imported, long dataVersion) {
    }

    record Entry(String id, String fileId, String fileName, String bank, Extractor.Item item) {
    }

    private static final class Session
    {
        final String id = UUID.randomUUID().toString();
        final UUID owner;
        final UUID workspace;
        final Instant expiresAt;
        DatabaseCsvWorkspaceAccess.Snapshot snapshot;
        final List<FileInfo> files = new ArrayList<>();
        final List<Entry> entries = new ArrayList<>();
        Set<String> selected = new HashSet<>(), excluded = new HashSet<>();
        String account = "", portfolio = "", targetAccount = "", targetPortfolio = "";
        volatile Result result;

        Session(UUID workspace, DatabaseCsvWorkspaceAccess.Snapshot snapshot, Instant now)
        {
            this.workspace = workspace;
            this.snapshot = snapshot;
            this.owner = WorkspaceService.currentUserId();
            this.expiresAt = now.plus(Duration.ofMinutes(45));
        }
    }

    private record Prepared(Preview preview, Client client, int imported) {
    }

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final DatabaseCsvWorkspaceAccess access;
    private final Clock clock;

    @Autowired
    PdfImportService(DatabaseCsvWorkspaceAccess access)
    {
        this(access, Clock.systemUTC());
    }

    PdfImportService(DatabaseCsvWorkspaceAccess access, Clock clock)
    {
        this.access = access;
        this.clock = clock;
    }

    Preview upload(UUID workspace, List<MultipartFile> uploads) throws IOException
    {
        if (uploads == null || uploads.isEmpty() || uploads.size() > 50)
            throw new IllegalArgumentException("Choose between 1 and 50 PDF files");
        var session = new Session(workspace, access.snapshot(workspace.toString()), clock.instant());
        Path directory = Files.createTempDirectory("portfolio-pdf-");
        var paths = new ArrayList<Path>();
        var fileInfos = new HashMap<String, FileInfo>();
        try
        {
            long totalBytes = 0;
            for (var upload : uploads)
            {
                totalBytes += upload.getSize();
                if (upload.isEmpty() || totalBytes > 50_000_000)
                    throw new IllegalArgumentException("PDF upload is empty or exceeds 50 MB");
                String original = Path.of(
                                upload.getOriginalFilename() == null ? "statement.pdf" : upload.getOriginalFilename())
                                .getFileName().toString();
                String id = UUID.randomUUID().toString();
                Path path = directory.resolve(id + "--" + original.replaceAll("[^a-zA-Z0-9._-]", "_"));
                upload.transferTo(path);
                paths.add(path);
                fileInfos.put(path.getFileName().toString(), new FileInfo(id, original, false, List.of()));
            }
            var errors = new HashMap<java.io.File, List<Exception>>();
            var extracted = HeadlessPdfExtraction.extract(session.snapshot.client(),
                            paths.stream().map(Path::toFile).toList(), errors);
            for (Path path : paths)
            {
                var info = fileInfos.get(path.getFileName().toString());
                var exceptions = errors.get(path.toFile());
                List<String> messages = exceptions == null ? List.of()
                                : exceptions.stream()
                                                .map(e -> e.getMessage() == null
                                                                ? "PDF cannot be read or is unsupported"
                                                                : e.getMessage())
                                                .distinct().toList();
                if (exceptions != null && messages.isEmpty())
                    messages = List.of("PDF has no supported text-based statement");
                session.files.add(new FileInfo(info.id(), info.name(), false, messages));
            }
            var securityFiles = new HashMap<String, FileInfo>();
            extracted.values().stream().flatMap(List::stream)
                            .filter(i -> i.getSecurity() != null && fileInfos.containsKey(i.getSource()))
                            .forEach(i -> securityFiles.putIfAbsent(i.getSecurity().getUUID(),
                                            fileInfos.get(i.getSource())));
            for (var bank : extracted.entrySet())
                for (var item : bank.getValue())
                {
                    FileInfo info = fileInfos.get(item.getSource());
                    if (info == null && item.getSecurity() != null)
                        info = securityFiles.get(item.getSecurity().getUUID());
                    if (info == null)
                        info = session.files.getFirst();
                    if (item.getSubject() instanceof name.abuchen.portfolio.model.Transaction tx)
                        tx.setSource(info.name());
                    if (item.getSubject() instanceof name.abuchen.portfolio.model.CrossEntry entry)
                        entry.setSource(info.name());
                    var entry = new Entry(UUID.randomUUID().toString(), info.id(), info.name(),
                                    bank.getKey().getLabel(), item);
                    session.entries.add(entry);
                    session.selected.add(entry.id());
                }
            var prepared = prepare(session);
            prepared.preview().items().stream().filter(ItemInfo::duplicate)
                            .forEach(i -> session.selected.remove(i.id()));
            sessions.put(session.id, session);
            return prepare(session).preview();
        }
        finally
        {
            for (Path path : paths)
                Files.deleteIfExists(path);
            Files.deleteIfExists(directory);
        }
    }

    Preview update(UUID workspace, String id, Update update)
    {
        var session = session(workspace, id);
        synchronized (session)
        {
            if (session.result != null)
                throw new IllegalArgumentException("Import already confirmed");
            var known = session.entries.stream().map(Entry::id).collect(java.util.stream.Collectors.toSet());
            var knownFiles = session.files.stream().map(FileInfo::id).collect(java.util.stream.Collectors.toSet());
            if (update == null || update.selectedIds() == null || update.excludedFiles() == null
                            || !known.containsAll(update.selectedIds())
                            || !knownFiles.containsAll(update.excludedFiles()))
                throw new IllegalArgumentException("Unknown import selection");
            if (!ImportedItemSupport.blank(update.accountId()))
                ImportedItemSupport.account(session.snapshot.client(), update.accountId());
            if (!ImportedItemSupport.blank(update.portfolioId()))
                ImportedItemSupport.portfolio(session.snapshot.client(), update.portfolioId());
            if (!ImportedItemSupport.blank(update.targetAccountId()))
                ImportedItemSupport.account(session.snapshot.client(), update.targetAccountId());
            if (!ImportedItemSupport.blank(update.targetPortfolioId()))
                ImportedItemSupport.portfolio(session.snapshot.client(), update.targetPortfolioId());
            session.account = update.accountId();
            session.portfolio = update.portfolioId();
            session.targetAccount = update.targetAccountId();
            session.targetPortfolio = update.targetPortfolioId();
            session.selected = new HashSet<>(update.selectedIds());
            session.excluded = new HashSet<>(update.excludedFiles());
            return prepare(session).preview();
        }
    }

    Preview createEntity(UUID workspace, String id, BookingService.EntityRequest request)
    {
        var session = session(workspace, id);
        synchronized (session)
        {
            if (session.result != null)
                throw new IllegalArgumentException("Import already confirmed");
            String entityId = BookingModel.createEntity(session.snapshot.client(), request);
            if (request.kind().equals("ACCOUNT"))
                session.account = entityId;
            if (request.kind().equals("PORTFOLIO"))
                session.portfolio = entityId;
            return prepare(session).preview();
        }
    }

    @Transactional
    Result confirm(UUID workspace, String id)
    {
        var session = session(workspace, id);
        synchronized (session)
        {
            if (session.result != null)
                return session.result;
            var prepared = prepare(session);
            if (!prepared.preview().canConfirm())
                throw new IllegalArgumentException(
                                "Resolve or explicitly exclude blocking PDF errors before confirmation");
            var result = access.commit(workspace.toString(), session.snapshot.dataVersion(),
                            session.snapshot.classificationToken(), prepared.client());
            var response = new Result(prepared.imported(), result.dataVersion());
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization()
            {
                @Override
                public void afterCommit()
                {
                    synchronized (session)
                    {
                        session.result = response;
                        session.entries.clear();
                        session.files.clear();
                        session.snapshot = null;
                        session.selected.clear();
                        session.excluded.clear();
                    }
                }
            });
            return response;
        }
    }

    void cancel(UUID workspace, String id)
    {
        var session = session(workspace, id);
        synchronized (session)
        {
            sessions.remove(id, session);
        }
    }

    void discardForWorkspaces(Set<UUID> workspaceIds)
    {
        sessions.values().removeIf(session -> workspaceIds.contains(session.workspace));
    }

    private Session session(UUID workspace, String id)
    {
        access.currentClient(workspace.toString());
        var session = sessions.get(id);
        if (session == null || !session.workspace.equals(workspace)
                        || !session.owner.equals(WorkspaceService.currentUserId()))
            throw new ResourceNotFoundException("PDF import session not found");
        if (!session.expiresAt.isAfter(clock.instant()))
        {
            sessions.remove(id, session);
            throw new ResourceNotFoundException("PDF import session expired; upload again");
        }
        return session;
    }

    void cleanup(CleanupJobs.Progress progress)
    {
        var now = clock.instant();
        sessions.forEach((id, session) -> {
            if (!session.expiresAt.isAfter(now) && sessions.remove(id, session))
                progress.removed();
        });
    }

    private Prepared prepare(Session session)
    {
        Client client;
        try
        {
            client = ClientFactory.duplicate(session.snapshot.client());
        }
        catch (IOException e)
        {
            throw new IllegalStateException("Unable to prepare PDF preview", e);
        }
        var context = ImportedItemSupport.context(client, session.account, session.portfolio, session.targetAccount,
                        session.targetPortfolio);
        var infos = new ArrayList<ItemInfo>();
        boolean blocked = false;
        int imported = 0;
        for (var file : session.files)
            if (!session.excluded.contains(file.id()) && !file.errors().isEmpty())
                blocked = true;
        for (var entry : session.entries)
        {
            var item = entry.item();
            if (item.getSecurity() != null && !(item instanceof Extractor.SecurityItem))
                client.getSecurities().stream().filter(s -> s.getUUID().equals(item.getSecurity().getUUID()))
                                .findFirst().ifPresent(item::setSecurity);
            boolean supported = item instanceof Extractor.TransactionItem || item instanceof Extractor.BuySellEntryItem
                            || item instanceof Extractor.SecurityItem || item instanceof Extractor.AccountTransferItem
                            || item instanceof Extractor.PortfolioTransferItem;
            var validation = supported ? ImportedItemSupport.validate(client, item, context)
                            : new ImportedItemSupport.Validation(true, false, List.of(
                                            "This extracted item type is not supported by database persistence; explicitly exclude it"));
            boolean selected = session.selected.contains(entry.id()) && !session.excluded.contains(entry.fileId());
            if (selected && (validation.blocking() || validation.duplicate()))
                blocked = true;
            if (selected && !validation.blocking() && !validation.duplicate())
            {
                var status = item.apply(new InsertAction(client), context);
                if (status.getCode() == ImportAction.Status.Code.ERROR
                                || status.getCode() == ImportAction.Status.Code.SKIP)
                    blocked = true;
                else if (!(item instanceof Extractor.SecurityItem))
                    imported++;
            }
            infos.add(new ItemInfo(entry.id(), entry.fileId(), entry.fileName(), entry.bank(),
                            item.getTypeInformation(), item.getClass().getSimpleName(),
                            item.getDate() == null ? null : item.getDate().toLocalDate(),
                            item.getAmount() == null ? null : PortfolioService.moneyValue(item.getAmount()),
                            item.getSecurity() == null ? null : item.getSecurity().getName(), selected,
                            validation.blocking(), validation.duplicate(), validation.messages()));
        }
        var files = session.files.stream()
                        .map(f -> new FileInfo(f.id(), f.name(), session.excluded.contains(f.id()), f.errors()))
                        .toList();
        return new Prepared(new Preview(session.id, session.snapshot.dataVersion(), session.expiresAt, session.account,
                        session.portfolio, files, List.copyOf(infos), !blocked && imported > 0,
                        new PortfolioService(session.snapshot.client()).getAccounts(),
                        new PortfolioService(session.snapshot.client()).getPortfolios(), session.targetAccount,
                        session.targetPortfolio), client, imported);
    }
}
