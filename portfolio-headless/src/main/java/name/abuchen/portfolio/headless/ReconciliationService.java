package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.ReconciliationModel.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.JsonNode;

@Service
class ReconciliationService
{
    private static final Duration LIFETIME = Duration.ofMinutes(45);
    private static final long MAX_UPLOAD_BYTES = 20_000_000;
    private static final int MAX_SESSIONS = 20;
    private static final Decisions EMPTY = new Decisions(List.of(), List.of(), List.of());
    private static final Map<String, String> AI_COLUMNS = Map.ofEntries(Map.entry("date", "date"), Map.entry("amount", "value"),
                    Map.entry("currency", "currency"), Map.entry("type", "type"), Map.entry("isin", "isin"),
                    Map.entry("wkn", "wkn"), Map.entry("shares", "shares"), Map.entry("tax", "taxes"),
                    Map.entry("fee", "fees"), Map.entry("note", "note"));


    private static final class Run
    {
        final UUID id = UUID.randomUUID();
        final UUID owner;
        final UUID workspace;
        final boolean importOnly;
        final Instant expiresAt = Instant.now().plus(LIFETIME);
        final Map<String, ReconciliationDocument> files;
        final Set<String> aiFiles = new LinkedHashSet<>();
        final Set<String> aiFailures = new LinkedHashSet<>();
        final Set<String> aiReviewed = new LinkedHashSet<>();
        final List<String> consents = new ArrayList<>();
        Decisions decisions = EMPTY;
        Disclosure disclosure;
        ReviewDisclosure reviewDisclosure;
        List<ReconciliationReview.Group> reviewGroups = List.of();
        Map<Source, String> reviewOwners = Map.of();
        ReconciliationReview.Evaluation bookingReview;
        final Map<String, String> reviewSelections = new HashMap<>();
        final Map<String, Boolean> transferSelections = new HashMap<>();
        final Map<String, ReconciliationBookingAmounts.Override> amountEdits = new LinkedHashMap<>();

        void clearBookingReview()
        {
            reviewDisclosure = null;
            bookingReview = null;
            reviewSelections.clear();
        }
        Proposal proposal;
        ReconciliationChanges.Plan plan;
        Result result;
        List<FileStatus> status = List.of();
        Map<String, Map<Integer, String>> csvRowIssues = Map.of();
        List<Control> aiControls = List.of();
        List<Action> aiActions = List.of();
        Map<String, ReconciliationPdfStatement> aiStatements = Map.of();

        Run(UUID owner, UUID workspace, Map<String, ReconciliationDocument> files, boolean importOnly)
        {
            this.owner = owner;
            this.workspace = workspace;
            this.files = files;
            this.importOnly = importOnly;
        }

        void release()
        {
            files.clear();
            aiFiles.clear();
            aiFailures.clear();
            aiReviewed.clear();
            consents.clear();
            disclosure = null;
            clearBookingReview();
            reviewGroups = List.of();
            reviewOwners = Map.of();
            proposal = null;
            plan = null;
            status = List.of();
            aiActions = List.of();
            aiControls = List.of();
            aiStatements = Map.of();
            decisions = EMPTY;
            amountEdits.clear();
            transferSelections.clear();
        }
    }

    private final DatabaseCsvWorkspaceAccess access;
    private final ReconciliationImports imports;
    private final ReconciliationChanges changes;
    private final BookingService bookings;
    private final ReconciliationAi ai;
    private final Map<UUID, Run> runs = new ConcurrentHashMap<>();

    ReconciliationService(DatabaseCsvWorkspaceAccess access, ReconciliationImports imports, ReconciliationChanges changes,
                    BookingService bookings, ReconciliationAi ai)
    {
        this.access = access;
        this.imports = imports;
        this.changes = changes;
        this.bookings = bookings;
        this.ai = ai;
    }

    Provider provider(UUID workspace)
    {
        access.currentVersion(workspace.toString());
        return ai.provider();
    }

    View upload(UUID workspace, List<MultipartFile> files, String mode) throws IOException
    {
        access.currentVersion(workspace.toString());
        if (!Set.of("import", "reconcile").contains(mode))
            throw new IllegalArgumentException("Unknown reconciliation mode");
        if (files == null || files.isEmpty() || files.size() > 30 || files.stream().anyMatch(MultipartFile::isEmpty)
                        || files.stream().mapToLong(MultipartFile::getSize).sum() > MAX_UPLOAD_BYTES)
            throw new IllegalArgumentException("Choose 1–30 CSV or PDF files with a combined size of at most 20 MB");
        var documents = new LinkedHashMap<String, ReconciliationDocument>();
        var names = new LinkedHashSet<String>();
        for (var file : files)
        {
            var document = new ReconciliationDocument(file);
            if (!names.add(document.getOriginalFilename()))
                throw new IllegalArgumentException("Use distinct filenames within a reconciliation");
            documents.put(document.id(), document);
        }
        var run = new Run(WorkspaceService.currentUserId(), workspace, documents, "import".equals(mode));
        prepare(run);
        synchronized (runs)
        {
            if (runs.size() >= MAX_SESSIONS)
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many active reconciliations");
            runs.put(run.id, run);
        }
        return view(run);
    }

    View get(UUID workspace, UUID id)
    {
        var run = run(workspace, id);
        synchronized (run)
        {
            requireActive(run);
            return view(run);
        }
    }

    View decide(UUID workspace, UUID id, Decisions request) throws IOException
    {
        var run = run(workspace, id);
        synchronized (run)
        {
            editable(run);
            if (request == null || request.files() == null || request.controls() == null || request.actions() == null
                            || request.files().size() > 30 || request.controls().size() > 1000
                            || request.actions().size() > 1000 || request.approvedSpinOffs().size() > 1000)
                throw new IllegalArgumentException("Invalid reconciliation decisions");
            var decisions = new LinkedHashSet<String>();
            for (var file : request.files())
                if (!run.files.containsKey(file.fileId()) || !decisions.add(file.fileId()))
                    throw new IllegalArgumentException("Unknown or repeated file decision");
            request.controls().forEach(control -> source(run, control.source()));
            request.approvedSpinOffs().forEach(approval -> source(run, approval.source()));
            request.actions().forEach(action -> {
                source(run, action.source());
                if (action.type() == null || run.importOnly && action.type() != ActionType.CREATE)
                    throw new IllegalArgumentException("Select a supported action for this workflow");
                if (action.control() != null && !action.source().equals(action.control().source()))
                    throw new IllegalArgumentException("The adjustment and statement value must use the same evidence");
            });
            run.decisions = request;
            run.disclosure = null;
            run.clearBookingReview();
            prepare(run);
            return view(run);
        }
    }

    View editAmounts(UUID workspace, UUID id, AmountEditRequest request) throws IOException
    {
        var run = run(workspace, id);
        synchronized (run)
        {
            editable(run);
            if (request == null || request.key() == null || run.proposal == null
                            || !run.proposal.token().equals(request.token()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Refresh preview"); //$NON-NLS-1$
            long dataVersion = run.proposal.dataVersion();
            var previous = run.amountEdits.get(request.key());
            if (request.reset())
            {
                if (previous == null)
                    throw new IllegalArgumentException("Refresh preview"); //$NON-NLS-1$
                run.amountEdits.remove(request.key());
            }
            else
            {
                var row = run.proposal.changes().stream().filter(change -> request.key().equals(change.amountEditKey()))
                                .findFirst().orElseThrow(() -> new IllegalArgumentException(
                                                "Refresh preview")); //$NON-NLS-1$
                run.amountEdits.put(request.key(), ReconciliationBookingAmounts.Override.parse(request, row.source()));
            }
            run.disclosure = null;
            run.reviewDisclosure = null;
            try
            {
                prepare(run, dataVersion);
            }
            catch (IOException | RuntimeException e)
            {
                if (previous == null)
                    run.amountEdits.remove(request.key());
                else
                    run.amountEdits.put(request.key(), previous);
                throw e;
            }
            return view(run);
        }
    }

    Disclosure disclosure(UUID workspace, UUID id)
    {
        var run = run(workspace, id);
        synchronized (run)
        {
            editable(run);
            var provider = ai.provider();
            if (!provider.enabled())
                throw new IllegalArgumentException("AI is disabled");
            int samplesPerFile = Math.max(6, Math.min(12, 120 / run.files.size()));
            var excerpts = run.files.values().stream().filter(ReconciliationDocument::hasReadableText)
                            .flatMap(file -> excerpts(file, samplesPerFile, run.csvRowIssues.getOrDefault(file.id(), Map.of())).stream()).toList();
            if (excerpts.isEmpty())
                throw new IllegalArgumentException("No locally readable excerpts are available");
            var options = bookings.options(workspace);
            var owners = new ArrayList<OwnerExcerpt>();
            options.accounts().forEach(account -> owners.add(new OwnerExcerpt(account.id(), "ACCOUNT",
                            ReconciliationDocument.minimized(account.name()), account.currency())));
            var snapshots = run.files.values().stream().map(ReconciliationDocument::positions).filter(java.util.Objects::nonNull).toList();
            var portfolioClient = snapshots.isEmpty() ? null : access.currentClient(workspace.toString());
            options.portfolios().forEach(portfolio -> owners.add(new OwnerExcerpt(portfolio.id(), "PORTFOLIO",
                            ReconciliationDocument.minimized(portfolio.name()) + (portfolioClient == null ? "" :
                                            " " + snapshots.stream()
                                                            .flatMap(report -> report.identifiersIn(ImportedItemSupport.portfolio(portfolioClient, portfolio.id())).stream())
                                                            .distinct().limit(30).collect(java.util.stream.Collectors.joining(" "))), null)));
            run.disclosure = new Disclosure(UUID.randomUUID(), provider.recipient(), excerpts, List.copyOf(owners));
            return run.disclosure;
        }
    }

    static List<Excerpt> excerpts(ReconciliationDocument file, int samplesPerFile,
                    Map<Integer, String> csvRowIssues)
    {
        var excerpts = new ArrayList<Excerpt>();
        String label = ReconciliationDocument.minimized(file.getOriginalFilename().replace('_', ' '));
        if (!label.isBlank())
            excerpts.add(new Excerpt(file.id(), 0, label));
        var holdings = file.positions();
        if (holdings != null)
        {
            if (holdings.date() != null)
                excerpts.add(new Excerpt(file.id(), holdings.dateLine(), "Statement date " + holdings.date()));
            holdings.positions().stream().limit(samplesPerFile).forEach(position -> excerpts.add(new Excerpt(file.id(),
                            position.line(), "Position quantity " + position.quantity().toPlainString()
                                            + (position.isin().isBlank() ? "" : " ISIN " + position.isin())
                                            + (position.wkn().isBlank() ? "" : " WKN " + position.wkn()))));
            return excerpts;
        }
        if (file.csv() != null)
        {
            int header = file.csv().headerRecord();
            if (header > 0 && header <= file.csv().records().size())
                excerpts.add(new Excerpt(file.id(), header, file.csv().records().get(header - 1).cells().stream()
                                .map(cell -> ReconciliationDocument.minimized(cell).replace('|', ' '))
                                .collect(java.util.stream.Collectors.joining(" | "))));
        }
        var samples = file.lines().stream()
                        .filter(line -> file.csv() == null || line.number() != file.csv().headerRecord()).toList();
        var prioritized = java.util.stream.Stream.concat(samples.stream().filter(line -> csvRowIssues.containsKey(line.number())),
                        samples.stream().filter(line -> !csvRowIssues.containsKey(line.number())));
        prioritized.map(line -> new Excerpt(file.id(), line.number(), excerptText(line.text()),
                        csvRowIssues.get(line.number())))
                        .filter(excerpt -> !excerpt.text().isBlank()).limit(samplesPerFile).forEach(excerpts::add);
        if (file.pdf())
            file.lines().stream().filter(line -> line.text().matches("(?iu).*(?:cashkonto|closing balance|endsaldo).*"))
                            .limit(2).forEach(line -> {
                                if (excerpts.stream().noneMatch(excerpt -> excerpt.line() == line.number()))
                                    excerpts.add(new Excerpt(file.id(), line.number(), ReconciliationDocument.minimized(line.text())));
                            });
        var statement = ReconciliationPdfStatement.read(file);
        if (statement != null)
            statement.lines().stream().filter(number -> excerpts.stream().noneMatch(excerpt -> excerpt.line() == number))
                            .map(file::line).forEach(line -> excerpts.add(
                                            new Excerpt(file.id(), line.number(), ReconciliationDocument.minimized(line.text()))));
        return excerpts;
    }

    private static String excerptText(String text)
    {
        String minimized = ReconciliationDocument.minimized(text);
        return minimized.substring(0, Math.min(500, minimized.length()));
    }

    View analyze(UUID workspace, UUID id, Consent consent) throws IOException
    {
        var run = run(workspace, id);
        synchronized (run)
        {
            editable(run);
            var disclosure = run.disclosure;
            if (consent == null || disclosure == null || !disclosure.token().equals(consent.token()))
                throw new IllegalArgumentException("Review the excerpts before sending them");
            run.disclosure = null;
            run.consents.add("AI excerpts → " + disclosure.recipient() + " (" + disclosure.excerpts().size() + ")");
            var options = bookings.options(workspace);
            var permitted = new LinkedHashSet<Source>();
            disclosure.excerpts().forEach(excerpt -> permitted.add(new Source(excerpt.fileId(), excerpt.line())));
            var grouped = new LinkedHashMap<String, List<Excerpt>>();
            disclosure.excerpts().forEach(excerpt -> grouped.computeIfAbsent(excerpt.fileId(), ignored -> new ArrayList<>()).add(excerpt));
            var suggestions = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
            run.aiFailures.clear();
            run.aiReviewed.clear();
            IOException failure = null;
            try (var workers = java.util.concurrent.Executors.newFixedThreadPool(Math.min(3, grouped.size())))
            {
                var requests = new LinkedHashMap<String, java.util.concurrent.Future<JsonNode>>();
                grouped.forEach((fileId, excerpts) -> {
                    var document = file(run, fileId);
                    var payload = new LinkedHashMap<String, Object>();
                    payload.put("fileId", fileId);
                    payload.put("documentType", document.positions() != null ? "HOLDINGS" : document.pdf() ? "PDF" : "CSV");
                    payload.put("excerpts", excerpts);
                    payload.put("owners", disclosure.owners());
                    if (document.csv() != null && document.positions() == null)
                    {
                        int header = document.csv().headerRecord();
                        excerpts.stream().filter(excerpt -> excerpt.line() == header).findFirst().ifPresent(excerpt -> {
                            payload.put("csvHeaderLine", header);
                            payload.put("csvColumnLabels", java.util.Arrays.stream(excerpt.text().split("\\|", -1))
                                            .map(String::strip).toList());
                        });
                    }
                    requests.put(fileId, workers.submit(() -> analyzeFile(payload)));
                });
                for (var response : requests.entrySet())
                {
                    try
                    {
                        response.getValue().get().forEach(suggestions::add);
                        run.aiReviewed.add(response.getKey());
                    }
                    catch (InterruptedException e)
                    {
                        requests.values().forEach(task -> task.cancel(true));
                        Thread.currentThread().interrupt();
                        throw providerUnavailable(e);
                    }
                    catch (java.util.concurrent.ExecutionException e)
                    {
                        run.aiFailures.add(response.getKey());
                        failure = new IOException("A file analysis failed", e.getCause());
                    }
                }
            }
            if (run.aiFailures.size() == grouped.size())
                throw providerUnavailable(failure);
            applySuggestions(run, suggestions, permitted, options);
            run.clearBookingReview();
            prepare(run);
            return view(run);
        }
    }

    @SuppressWarnings("nls")
    ReviewDisclosure reviewDisclosure(UUID workspace, UUID id)
    {
        var run = run(workspace, id);
        synchronized (run)
        {
            editable(run);
            verifyReviewRevision(run);
            var provider = ai.provider();
            if (run.importOnly || !provider.enabled() || run.reviewGroups.isEmpty())
                throw new IllegalArgumentException("There are no bookings available for AI review.");
            String model = ai.reviewModel(false);
            String stronger = ai.reviewModel(true);
            var balances = run.proposal.comparisons().stream().filter(c -> c.security() == null && c.source() != null
                            && c.expected() != null).map(c -> new ReviewBalance(c.source(),
                                            ReconciliationReview.scope(run.id, run.reviewOwners.get(c.source())), c.date(), c.unit(),
                                            c.after(), c.expected())).toList();
            run.reviewDisclosure = new ReviewDisclosure(UUID.randomUUID(), provider.recipient(), model,
                            java.util.Objects.equals(model, stronger) ? null : stronger,
                            run.reviewGroups.stream().map(ReconciliationReview.Group::wire).toList(), balances);
            return run.reviewDisclosure;
        }
    }

    @SuppressWarnings("nls")
    View review(UUID workspace, UUID id, Consent consent) throws IOException
    {
        var run = run(workspace, id);
        synchronized (run)
        {
            editable(run);
            verifyReviewRevision(run);
            var disclosure = run.reviewDisclosure;
            if (consent == null || disclosure == null || !disclosure.token().equals(consent.token()))
                throw new IllegalArgumentException("Review the booking data before sending them.");
            run.reviewDisclosure = null;
            run.consents.add("AI booking review → " + disclosure.recipient() + " (" + disclosure.groups().size() + ")");
            var evaluated = ReconciliationReview.evaluate(ai, run.reviewGroups, disclosure.balances(),
                            disclosure.strongerModel() != null, false);
            verifyReviewRevision(run);
            run.reviewSelections.clear();
            run.bookingReview = evaluated;
            prepare(run);
            return view(run);
        }
    }

    @SuppressWarnings("nls")
    View reviewSelection(UUID workspace, UUID id, ReviewSelection selection) throws IOException
    {
        var run = run(workspace, id);
        synchronized (run)
        {
            editable(run);
            verifyReviewRevision(run);
            if (selection == null || !run.proposal.token().equals(selection.token()) || run.proposal.review() == null)
                throw new IllegalArgumentException("Refresh the review before choosing a correction.");
            var offered = run.proposal.review().findings().stream().flatMap(finding -> finding.alternatives().stream())
                            .anyMatch(alternative -> alternative.id().equals(selection.alternativeId()));
            if (!offered)
                throw new IllegalArgumentException("This correction is no longer available.");
            var group = run.bookingReview.findings().stream().map(ReconciliationReview.Finding::group)
                            .filter(candidate -> candidate.omissions().stream().anyMatch(
                                            omission -> omission.id().equals(selection.alternativeId())))
                            .findFirst().orElseThrow();
            run.reviewSelections.put(group.wire().id(), selection.selected() ? selection.alternativeId() : "");
            prepare(run);
            return view(run);
        }
    }

    @SuppressWarnings("nls")
    View transferSelection(UUID workspace, UUID id, TransferSelection selection) throws IOException
    {
        var run = run(workspace, id);
        synchronized (run)
        {
            editable(run);
            verifyReviewRevision(run);
            if (selection == null || !run.proposal.token().equals(selection.token()))
                throw new WorkspaceRevisionConflictException("Refresh preview");
            var candidate = run.proposal.transfers().stream().filter(value -> value.id().equals(selection.candidateId()))
                            .findFirst().orElseThrow(() -> new WorkspaceRevisionConflictException("Refresh preview"));
            if (!candidate.available() || candidate.selected() == selection.selected())
                throw new WorkspaceRevisionConflictException("Refresh preview");

            long version = run.proposal.dataVersion();
            var previousProposal = run.proposal;
            var previousPlan = run.plan;
            var previous = run.transferSelections.put(candidate.id(), selection.selected());
            try
            {
                prepare(run, version);
                if (run.proposal.transfers().stream().noneMatch(value -> value.id().equals(candidate.id())
                                && value.selected() == selection.selected()))
                    throw new WorkspaceRevisionConflictException("Refresh preview");
            }
            catch (IOException | RuntimeException e)
            {
                if (previous == null)
                    run.transferSelections.remove(candidate.id());
                else
                    run.transferSelections.put(candidate.id(), previous);
                run.proposal = previousProposal;
                run.plan = previousPlan;
                throw e;
            }
            run.reviewDisclosure = null;
            return view(run);
        }
    }

    @SuppressWarnings("nls")
    private void verifyReviewRevision(Run run)
    {
        if (run.proposal == null || access.currentVersion(run.workspace.toString()) != run.proposal.dataVersion())
            throw new WorkspaceRevisionConflictException("Portfolio changed while reviewing the proposal");
    }

    private JsonNode analyzeFile(Map<String, Object> payload) throws IOException, InterruptedException
    {
        try
        {
            return ai.analyze(payload);
        }
        catch (IOException e)
        {
            String message = e.getMessage();
            if (Thread.currentThread().isInterrupted() || message != null
                            && message.matches("AI provider returned HTTP 4(?!29)[0-9]{2}"))
                throw e;
            Thread.sleep(750);
            return ai.analyze(payload);
        }
    }

    Result confirm(UUID workspace, UUID id, Confirmation request)
    {
        access.currentVersion(workspace.toString());
        var recorded = changes.recordedResult(workspace, id);
        if (recorded != null)
            return recorded;
        var run = run(workspace, id);
        synchronized (run)
        {
            requireActive(run);
            if (run.result != null)
                return run.result;
            if (request == null || run.plan == null || run.proposal == null || !run.proposal.canConfirm()
                            || !run.proposal.token().equals(request.token()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Review the current proposal before saving");
            run.result = changes.commit(workspace, id, run.plan);
            run.release();
            return run.result;
        }
    }

    private static ResponseStatusException providerUnavailable(Throwable cause)
    {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "The AI provider could not process this request. Local editing remains available.", cause);
    }

    void cancel(UUID workspace, UUID id)
    {
        var run = run(workspace, id);
        synchronized (run)
        {
            runs.remove(id);
            run.release();
        }
    }

    void discardForWorkspaces(Set<UUID> workspaceIds)
    {
        for (var run : runs.values())
            if (workspaceIds.contains(run.workspace))
                synchronized (run)
                {
                    runs.remove(run.id, run);
                    run.release();
                }
    }

    List<BookingChoice> search(UUID workspace, UUID id, String ownerId, LocalDate date)
    {
        var run = run(workspace, id);
        synchronized (run)
        {
            editable(run);
            var client = access.currentClient(workspace.toString());
            return BookingModel.allLegs(client).stream().filter(pair -> pair.getOwner().getUUID().equals(ownerId))
                            .filter(pair -> date == null || pair.getTransaction().getDateTime().toLocalDate().equals(date))
                            .sorted(name.abuchen.portfolio.model.TransactionPair.BY_DATE.reversed()).limit(100)
                            .map(pair -> new BookingChoice(pair.getTransaction().getUUID(), BookingModel.draft(pair))).toList();
        }
    }

    record BookingChoice(String id, BookingModel.Draft draft) {}

    void cleanup(CleanupJobs.Progress progress)
    {
        var now = Instant.now();
        for (var run : runs.values())
            if (!now.isBefore(run.expiresAt))
                synchronized (run)
                {
                    if (runs.remove(run.id, run))
                    {
                        run.release();
                        progress.removed();
                    }
                }
    }

    private void prepare(Run run) throws IOException
    {
        prepare(run, null);
    }

    private void prepare(Run run, Long expectedVersion) throws IOException
    {
        run.plan = null;
        run.proposal = null;
        var snapshot = access.snapshot(run.workspace.toString());
        if (expectedVersion != null && snapshot.dataVersion() != expectedVersion)
            throw new WorkspaceRevisionConflictException("Refresh preview"); //$NON-NLS-1$
        var fileDecisions = new LinkedHashMap<String, FileDecision>();
        run.decisions.files().forEach(decision -> fileDecisions.put(decision.fileId(), decision));
        var prepared = imports.prepare(run.workspace, snapshot, List.copyOf(run.files.values()), fileDecisions, run.aiFiles,
                        run.aiStatements);
        if (access.currentVersion(run.workspace.toString()) != snapshot.dataVersion())
            throw new WorkspaceRevisionConflictException("Portfolio changed while preparing the proposal");
        var issues = new ArrayList<>(prepared.issues());
        run.csvRowIssues = prepared.csvRowIssues();
        var client = prepared.client();
        // PDF preparation may have used the original working copy when no CSV was applied.
        var original = access.snapshot(run.workspace.toString());
        if (original.dataVersion() != snapshot.dataVersion()
                        || !java.util.Objects.equals(original.classificationToken(), snapshot.classificationToken()))
            throw new WorkspaceRevisionConflictException("Portfolio changed while preparing the proposal");
        var before = ReconciliationChanges.legs(original.client());
        var target = new HashMap<String, FileStatus>();
        prepared.status().forEach(status -> target.put(status.fileId(), status));
        for (var file : run.files.values())
            target.computeIfAbsent(file.id(), key -> {
                var detected = ReconciliationImports.targets(original.client(), file, fileDecisions.get(key));
                return new FileStatus(key, detected.accountId(), detected.portfolioId(), List.of(), List.of(),
                                run.aiFiles.contains(key));
            });
        run.status = run.files.keySet().stream().map(target::get).map(status -> {
            var messages = new ArrayList<>(status.issues());
            if (run.aiFailures.contains(status.fileId()))
                messages.add("The AI provider could not analyze this file. Retry the analysis.");
            return new FileStatus(status.fileId(), status.accountId(), status.portfolioId(), status.columns(),
                            messages, status.ai(), run.aiReviewed.contains(status.fileId()), status.holdings());
        }).toList();

        var suggestedControls = new LinkedHashSet<Control>();
        suggestedControls.addAll(run.aiControls);
        suggestedControls.addAll(prepared.statementControls());
        run.files.forEach((id, file) -> suggestedControls.addAll(ReconciliationEvidence.controls(file, target.get(id))));
        var includedControls = new LinkedHashMap<List<String>, Control>();
        suggestedControls.forEach(control -> includedControls.put(controlKey(control), control));
        run.decisions.controls().forEach(control -> includedControls.put(controlKey(control), control));

        record SpinOffKey(String portfolioId, String isin, LocalDate date) {}
        var spinOffs = new LinkedHashMap<SpinOffKey, SpinOff>();
        for (var spinOff : prepared.spinOffs())
        {
            var existing = spinOffs.putIfAbsent(new SpinOffKey(spinOff.portfolioId(), spinOff.isin(), spinOff.date()), spinOff);
            if (existing != null && existing.shares().compareTo(spinOff.shares()) != 0)
                issues.add("The uploads disagree about the number of shares in a spin-off.");
        }
        boolean spinOffDecisionPending = false;
        for (var spinOff : spinOffs.values())
        {
            if (!run.decisions.approvedSpinOffs().contains(new SpinOffApproval(spinOff.source(), spinOff.portfolioId())))
            {
                spinOffDecisionPending = true;
                continue;
            }
            if (!issues.isEmpty())
                continue;
            try
            {
                ReconciliationChanges.applySpinOff(client, spinOff, file(run, spinOff.source().fileId()).getOriginalFilename(),
                                prepared.evidence());
            }
            catch (IllegalArgumentException | ArithmeticException | ResourceNotFoundException e)
            {
                issues.add(e.getMessage());
            }
        }

        var safeCorrections = ReconciliationEvidence.localCorrections(original.client(), client, prepared.income(), run.files)
                        .stream().filter(action -> !run.importOnly || action.type() == ActionType.DELETE
                                        && !before.containsKey(action.transactionId())).toList();
        var automatic = safeCorrections.stream().filter(candidate -> run.decisions.actions().stream()
                        .noneMatch(action -> java.util.Objects.equals(candidate.transactionId(), action.transactionId()))).toList();
        var pendingActions = new ArrayList<>(automatic);
        if (!run.importOnly)
            pendingActions.addAll(prepared.corporateCorrections().stream().filter(candidate -> run.decisions.actions()
                            .stream().noneMatch(action -> candidate.transactionId().equals(action.transactionId()))).toList());
        pendingActions.addAll(run.decisions.actions());
        // Adjustments use the remaining difference after ordinary bookings and corporate actions.
        pendingActions.sort(java.util.Comparator.comparing(action -> action.type() == ActionType.CASH_ADJUSTMENT
                        || action.type() == ActionType.POSITION_ADJUSTMENT));
        Set<String> editedAmounts = Set.of();
        boolean amountsApplied = run.amountEdits.isEmpty();
        for (var action : new LinkedHashSet<>(pendingActions))
        {
            if (!amountsApplied && (action.type() == ActionType.CASH_ADJUSTMENT
                            || action.type() == ActionType.POSITION_ADJUSTMENT))
            {
                editedAmounts = applyAmountEdits(run, before.keySet(), client, prepared.evidence(), issues);
                amountsApplied = true;
            }
            try
            {
                changes.apply(client, action, prepared.evidence());
                if (action.control() != null)
                    includedControls.put(controlKey(action.control()), action.control());
            }
            catch (IllegalArgumentException | ArithmeticException | ResourceNotFoundException e)
            {
                issues.add(e.getMessage());
                break;
            }
        }

        if (!amountsApplied)
            editedAmounts = applyAmountEdits(run, before.keySet(), client, prepared.evidence(), issues);

        var rowResolutions = new ArrayList<>(prepared.rowResolutions());
        if (issues.isEmpty())
        {
            var ineligible = new HashSet<>(before.keySet());
            ineligible.addAll(editedAmounts);
            run.decisions.actions().stream().map(Action::transactionId).filter(java.util.Objects::nonNull)
                            .forEach(ineligible::add);
            var activeControls = includedControls.values().stream().filter(control -> {
                var decision = fileDecisions.get(control.source().fileId());
                return decision == null || !decision.exclude();
            }).toList();
            rowResolutions.addAll(ReconciliationIncomeAmounts.resolve(client, prepared.income(), activeControls,
                            prepared.evidence(), ineligible));
        }

        var fileNames = new LinkedHashMap<String, String>();
        run.files.forEach((id, file) -> fileNames.put(id, file.getOriginalFilename()));
        var unreviewedChanges = ReconciliationChanges.diff(before, ReconciliationChanges.legs(client),
                        prepared.evidence(), fileNames, run.aiFiles);
        var unresolved = new LinkedHashSet<Source>();
        run.csvRowIssues.forEach((fileId, rows) -> rows.keySet().forEach(line -> unresolved.add(new Source(fileId, line))));
        if (!run.importOnly)
        {
            var affectedAccounts = accountsWithRemainingDifferences(client, includedControls.values());
            prepared.reviewItems().stream().filter(entry -> entry.item().accountId() != null
                            && entry.item().dateTime() != null
                            && affectedAccounts.containsKey(entry.item().accountId())
                            && !entry.item().dateTime().toLocalDate().isAfter(affectedAccounts.get(entry.item().accountId())))
                            .map(ReconciliationImports.CsvReviewItem::source).forEach(unresolved::add);
        }
        run.reviewGroups = run.importOnly ? List.of() : ReconciliationReview.groups(run.id, run.files,
                        run.status, prepared.reviewItems(), unresolved, unreviewedChanges, before);
        var bookingReview = run.bookingReview == null ? null : applyBookingReview(run, client,
                        before.keySet(), prepared.evidence(), List.copyOf(includedControls.values()), editedAmounts);
        var transfers = ReconciliationTransfers.apply(client, before.keySet(), prepared.evidence(), run.files,
                        run.status, run.transferSelections);
        var comparisons = new ArrayList<Comparison>();
        for (var control : includedControls.values())
            try
            {
                var comparison = ReconciliationChanges.compare(original.client(), client, control);
                comparisons.add(comparison);
                if (comparison.remaining() != null && comparison.before().compareTo(comparison.expected()) == 0
                                && comparison.remaining().signum() != 0)
                    issues.add("The proposal would change a statement value that already matches: " + comparison.owner());
            }
            catch (IllegalArgumentException | ArithmeticException | ResourceNotFoundException e)
            {
                issues.add(e.getMessage());
            }

        var reviewOwners = new HashMap<Source, String>();
        includedControls.values().stream().filter(control -> control.source() != null
                        && ImportedItemSupport.blank(control.securityId()) && control.ownerId() != null)
                        .forEach(control -> reviewOwners.put(control.source(), control.ownerId()));
        run.reviewOwners = Map.copyOf(reviewOwners);
        var after = ReconciliationChanges.legs(client);
        var editableKeys = new HashMap<String, String>();
        ReconciliationBookingAmounts.targets(before.keySet(), after, prepared.evidence(), run.importOnly)
                        .forEach((key, ids) -> {
                            if (ids.size() == 1)
                                editableKeys.put(ids.getFirst(), key);
                        });
        var differences = ReconciliationChanges.diff(before, after, prepared.evidence(), fileNames, run.aiFiles)
                        .stream().map(change -> change.withAmountEditKey(editableKeys.get(change.transactionId()))).toList();
        addAffectedBalances(original.client(), client, before, after, differences, includedControls.values(), comparisons);
        var suggestions = new LinkedHashSet<>(run.aiActions);
        suggestions.removeAll(run.decisions.actions());
        suggestions.removeIf(action -> fileDecisions.containsKey(action.source().fileId())
                        && fileDecisions.get(action.source().fileId()).exclude());
        boolean canConfirm = issues.isEmpty() && !spinOffDecisionPending && !differences.isEmpty();
        run.proposal = new Proposal(UUID.randomUUID(), original.dataVersion(), canConfirm, differences,
                        List.copyOf(comparisons), issues.stream().distinct().toList(), List.copyOf(suggestedControls),
                        List.copyOf(suggestions), List.copyOf(spinOffs.values()), List.copyOf(rowResolutions), !run.reviewGroups.isEmpty(), bookingReview, transfers);
        if (canConfirm)
            run.plan = new ReconciliationChanges.Plan(original, client, after, differences, List.copyOf(run.consents));
    }

    private static Set<String> applyAmountEdits(Run run, Set<String> existing,
                    name.abuchen.portfolio.model.Client client, Map<String, Source> evidence, List<String> issues)
    {
        var legs = ReconciliationChanges.legs(client);
        var targets = ReconciliationBookingAmounts.targets(existing, legs, evidence, run.importOnly);
        var edited = new HashSet<String>();
        run.amountEdits.forEach((key, edit) -> {
            var ids = targets.getOrDefault(key, List.of());
            if (ids.size() != 1)
            {
                issues.add("Reset the unmatched amount correction."); //$NON-NLS-1$
                return;
            }
            var id = ids.getFirst();
            ReconciliationBookingAmounts.apply(legs.get(id), edit);
            if (edit.source() != null)
                evidence.putIfAbsent(id, edit.source());
            edited.add(id);
        });
        return edited;
    }

    private static Map<String, LocalDate> accountsWithRemainingDifferences(name.abuchen.portfolio.model.Client client,
                    java.util.Collection<Control> controls)
    {
        var accounts = new HashMap<String, LocalDate>();
        for (var control : controls)
        {
            if (!ImportedItemSupport.blank(control.securityId()) || control.date() == null || control.expected() == null)
                continue;
            try
            {
                if (ReconciliationChanges.value(client, control).compareTo(new BigDecimal(control.expected())) != 0)
                    accounts.merge(control.ownerId(), control.date(), (left, right) -> left.isAfter(right) ? left : right);
            }
            catch (IllegalArgumentException | ArithmeticException | ResourceNotFoundException e)
            {
                // Invalid controls are reported by the normal comparison loop.
            }
        }
        return accounts;
    }

    @SuppressWarnings("nls")
    private ReviewResult applyBookingReview(Run run, name.abuchen.portfolio.model.Client client, Set<String> existing, Map<String, Source> evidence,
                    List<Control> controls, Set<String> editedAmounts) throws IOException
    {
        var evaluation = run.bookingReview;
        var findings = new ArrayList<ReviewFinding>();
        var legs = ReconciliationChanges.legs(client);
        var bookingsBySource = new LinkedHashMap<Source, List<EvidenceBooking>>();
        for (var entry : legs.entrySet())
        {
            var source = evidence.get(entry.getKey());
            if (source != null)
                bookingsBySource.computeIfAbsent(source, key -> new ArrayList<>()).add(ReconciliationTransfers.booking(
                                entry.getValue(), source, run.files, existing.contains(entry.getKey())));
        }
        for (var finding : evaluation.findings())
        {
            var group = finding.group();
            var alternatives = new ArrayList<ReviewAlternative>();
            String selected = run.reviewSelections.get(group.wire().id());
            boolean automatic = false;
            for (var omission : group.omissions())
            {
                var transactionId = ReconciliationReview.transaction(omission, legs, evidence, existing);
                if (transactionId == null || editedAmounts.contains(transactionId))
                    continue;
                if (omission.existing())
                    bookingsBySource.computeIfAbsent(omission.source(), key -> new ArrayList<>()).add(
                                    ReconciliationTransfers.booking(legs.get(transactionId), omission.source(), run.files, true));
                var action = new Action(ActionType.DELETE, omission.source(), transactionId, null, null, null, null);
                var simulation = name.abuchen.portfolio.model.ClientFactory.duplicate(client);
                changes.apply(simulation, action, new HashMap<>());
                var affected = controls.stream().filter(control -> control.securityId() == null
                                || control.securityId().isBlank()).filter(control -> omission.account().equals(control.ownerId()))
                                .toList();
                if (affected.isEmpty())
                {
                    var account = ImportedItemSupport.account(client, omission.account());
                    var latest = account.getTransactions().stream().map(tx -> tx.getDateTime().toLocalDate())
                                    .max(LocalDate::compareTo).orElseThrow();
                    affected = List.of(new Control(omission.account(), null, latest, null, omission.source()));
                }
                var comparisons = affected.stream().map(control -> ReconciliationChanges.compare(client, simulation, control)).toList();
                boolean safe = comparisons.stream().filter(comparison -> comparison.expected() != null)
                                .allMatch(comparison -> comparison.remaining().abs()
                                                .compareTo(comparison.expected().subtract(comparison.before()).abs()) <= 0);
                boolean auto = selected == null && safe && omission.automatic() && !omission.existing()
                                && "COMPONENT".equals(finding.interpretation()) && finding.cited().equals(omission.source());
                if (auto)
                {
                    selected = omission.id();
                    automatic = true;
                }
                alternatives.add(new ReviewAlternative(omission.id(), omission.source(), omission.existing(),
                                omission.id().equals(selected), comparisons));
            }
            if (selected != null && !selected.isBlank())
            {
                String selectedId = selected;
                var omission = group.omissions().stream().filter(candidate -> candidate.id().equals(selectedId))
                                .findFirst().orElseThrow();
                var transactionId = ReconciliationReview.transaction(omission, legs, evidence, existing);
                if (transactionId != null && !editedAmounts.contains(transactionId))
                    changes.apply(client, new Action(ActionType.DELETE, omission.source(), transactionId,
                                    null, null, null, null), evidence);
                legs = ReconciliationChanges.legs(client);
            }
            var sources = group.wire().rows().stream().map(ReviewRow::source).toList();
            var bookings = sources.stream().flatMap(source -> {
                var rows = bookingsBySource.get(source);
                return rows != null ? rows.stream()
                                : java.util.stream.Stream.of(ReconciliationTransfers.booking(null, source, run.files, false));
            }).toList();
            var interpretation = "REVERSAL".equals(finding.interpretation()) && (sources.size() < 2 || alternatives.size() < 2)
                            ? "UNRESOLVED" : finding.interpretation();
            findings.add(new ReviewFinding(sources, interpretation, List.copyOf(alternatives), automatic, bookings));
        }
        return new ReviewResult(List.copyOf(findings), evaluation.reviewed(), evaluation.escalated(), evaluation.failed(),
                        evaluation.input(), evaluation.output(), evaluation.millis());
    }

    private static List<String> controlKey(Control control)
    {
        return List.of(control.source().fileId(), java.util.Objects.toString(control.ownerId(), ""),
                        java.util.Objects.toString(control.securityId(), ""), java.util.Objects.toString(control.date(), ""));
    }

    private static void addAffectedBalances(name.abuchen.portfolio.model.Client before,
                    name.abuchen.portfolio.model.Client after, Map<String, ReconciliationChanges.Leg> beforeLegs,
                    Map<String, ReconciliationChanges.Leg> afterLegs, List<Change> differences,
                    java.util.Collection<Control> controls, List<Comparison> comparisons)
    {
        record Holding(String owner, String security) {}
        var affected = new LinkedHashMap<Holding, LocalDate>();
        for (var change : differences)
            for (var leg : new ReconciliationChanges.Leg[] { beforeLegs.get(change.transactionId()),
                            afterLegs.get(change.transactionId()) })
            {
                if (leg == null)
                    continue;
                var pair = leg.pair();
                if (pair.getTransaction().getCrossEntry() instanceof name.abuchen.portfolio.model.AccountTransferEntry)
                {
                    LocalDate date = pair.getTransaction().getDateTime().toLocalDate();
                    affected.merge(new Holding(pair.getOwner().getUUID(), null), date, ReconciliationService::latest);
                    continue;
                }
                var draft = leg.draft();
                LocalDate date = draft.dateTime().toLocalDate();
                for (var account : new String[] { draft.accountId(), draft.targetAccountId() })
                    if (!ImportedItemSupport.blank(account))
                        affected.merge(new Holding(account, null), date, ReconciliationService::latest);
                for (var portfolio : new String[] { draft.portfolioId(), draft.targetPortfolioId() })
                    if (!ImportedItemSupport.blank(portfolio) && !ImportedItemSupport.blank(draft.securityId()))
                        affected.merge(new Holding(portfolio, draft.securityId()), date, ReconciliationService::latest);
            }
        for (var control : controls)
        {
            var security = ReconciliationChanges.findSecurity(after, control.securityId());
            affected.remove(new Holding(control.ownerId(), security == null ? null : security.getUUID()));
        }
        affected.forEach((holding, date) -> comparisons.add(ReconciliationChanges.compare(before, after,
                        new Control(holding.owner(), holding.security(), date, null, null))));
    }

    private static LocalDate latest(LocalDate first, LocalDate second)
    {
        return first.isAfter(second) ? first : second;
    }

    private void applySuggestions(Run run, JsonNode entries, Set<Source> permitted, BookingService.Options options)
    {
        var decisions = new LinkedHashMap<String, FileDecision>();
        run.decisions.files().forEach(decision -> decisions.put(decision.fileId(), decision));
        var controls = new LinkedHashSet<Control>();
        var drafts = new LinkedHashSet<Action>();
        var statements = new LinkedHashMap<String, ReconciliationPdfStatement>();
        var statementEvidence = new HashMap<String, ReconciliationPdfStatement.Evidence>();
        run.files.forEach((id, document) -> {
            var statement = ReconciliationPdfStatement.read(document);
            if (run.aiReviewed.contains(id) && statement != null && (!statement.rows().isEmpty() || statement.empty() != null))
            {
                statementEvidence.put(id, statement);
                var verified = statement.verify(document, entries, permitted);
                if (verified != null)
                {
                    statements.put(id, verified.statement());
                    if (verified.aiUsed())
                        run.aiFiles.add(id);
                }
            }
        });
        var client = access.currentClient(run.workspace.toString());
        for (var entry : entries)
        {
            var ref = new Source(entry.path("fileId").asText(), entry.path("line").asInt(-1));
            if (!permitted.contains(ref))
                continue;
            var file = file(run, ref.fileId());
            var status = run.status.stream().filter(value -> value.fileId().equals(ref.fileId())).findFirst().orElse(null);
            if (status == null)
                continue;
            var decision = decisions.getOrDefault(file.id(), new FileDecision(file.id(), false, status.accountId(),
                            status.portfolioId(), null, null));
            String role = entry.path("role").asText().toLowerCase(Locale.ROOT);
            String kind = entry.path("kind").asText();
            String identifier = entry.path("identifier").asText();
            if (file.positions() != null && !"OWNER".equals(kind))
            {
                var report = file.positions();
                String quantity = entry.path("shares").asText();
                if ("POSITION".equals(kind) && report.date() != null && report.date().toString().equals(entry.path("date").asText())
                                && !identifier.isBlank() && quantity.matches("[+-]?[0-9]{1,16}(?:\\.[0-9]{1,8})?")
                                && report.positions().stream().anyMatch(position -> position.line() == ref.line()
                                                && (identifier.equals(position.isin()) || identifier.equals(position.wkn()))
                                                && new BigDecimal(quantity).compareTo(position.quantity()) == 0))
                    run.aiFiles.add(file.id());
                continue;
            }
            if (statements.containsKey(file.id()) && ("BOOKING".equals(kind) || "BALANCE".equals(kind)))
                continue;
            if ("BALANCE".equals(kind) && statementEvidence.containsKey(file.id())
                            && statementEvidence.get(file.id()).closing().line() != ref.line())
                continue;
            String text = ref.line() == 0 ? file.getOriginalFilename().replace('_', ' ') : file.line(ref.line()).text();
            if ("COLUMN".equals(kind))
            {
                String field = AI_COLUMNS.get(role);
                int index = entry.path("column").asInt(-1);
                if (file.csv() == null || file.csv().headerRecord() != ref.line() || field == null
                                || !AutomaticCsvAnalyzer.supportsAiMapping(file.csv(), index, field))
                    continue;
                var columns = new ArrayList<>(decision.columns() == null ? status.columns().stream()
                                .map(column -> new ApiDtos.CsvColumnMapping(column.columnIndex(), column.targetField(),
                                                column.decimalSeparator(), column.typeMappings(), column.exactTypeMappings())).toList()
                                : decision.columns());
                if (columns.stream().anyMatch(column -> column.columnIndex() == index && field.equals(column.targetField())))
                {
                    run.aiFiles.add(file.id());
                    continue;
                }
                boolean canRepair = !status.issues().isEmpty() && run.decisions.files().stream()
                                .noneMatch(saved -> saved.fileId().equals(file.id()) && saved.columns() != null);
                var conflicts = columns.stream().filter(column -> !ImportedItemSupport.blank(column.targetField())
                                && (column.columnIndex() == index || field.equals(column.targetField()))).toList();
                if (columns.stream().anyMatch(column -> column.columnIndex() == index) && (conflicts.isEmpty()
                                || canRepair && conflicts.stream().noneMatch(column ->
                                                AutomaticCsvAnalyzer.supportsAiMapping(file.csv(), column.columnIndex(), column.targetField()))))
                {
                    columns.replaceAll(column -> column.columnIndex() == index
                                    ? new ApiDtos.CsvColumnMapping(index, field, null, List.of(), List.of())
                                    : conflicts.contains(column) ? new ApiDtos.CsvColumnMapping(column.columnIndex(), null, null, List.of(), List.of())
                                                    : column);
                    decisions.put(file.id(), new FileDecision(file.id(), decision.exclude(), decision.accountId(),
                                    decision.portfolioId(), columns, decision.amountSemantics()));
                    run.aiFiles.add(file.id());
                }
                continue;
            }
            if ("OWNER".equals(kind))
            {
                // Require the actual selected owner's sanitized label in the transmitted statement line.
                if ("account".equals(role) && ImportedItemSupport.blank(decision.accountId())
                                && options.accounts().stream().anyMatch(account -> account.id().equals(identifier)
                                                && labelInLine(account.name(), text)))
                {
                    decisions.put(file.id(), new FileDecision(file.id(), decision.exclude(), identifier,
                                    decision.portfolioId(), decision.columns(), decision.amountSemantics()));
                    run.aiFiles.add(file.id());
                }
                if ("portfolio".equals(role) && ImportedItemSupport.blank(decision.portfolioId())
                                && options.portfolios().stream().anyMatch(portfolio -> portfolio.id().equals(identifier)
                                                && (labelInLine(portfolio.name(), text) || file.positions() != null
                                                                && file.positions().supportsPortfolio(client, identifier, ref.line()))))
                {
                    decisions.put(file.id(), new FileDecision(file.id(), decision.exclude(), decision.accountId(),
                                    identifier, decision.columns(), decision.amountSemantics()));
                    run.aiFiles.add(file.id());
                }
                continue;
            }
            if (ref.line() == 0)
                continue;
            try
            {
                String encodedAmount = entry.path("amount").asText();
                if (!encodedAmount.matches("[+-]?[0-9]{1,16}(?:\\.[0-9]{1,8})?"))
                    continue;
                var amount = new BigDecimal(encodedAmount);
                var date = LocalDate.parse(entry.path("date").asText());
                if (ReconciliationDocument.amounts(text, text.contains(",")).stream().noneMatch(value -> value.compareTo(amount) == 0))
                    continue;
                boolean dateOnLine = ReconciliationDocument.dates(text).contains(date);
                if ("BOOKING".equals(kind) && dateOnLine && file.pdf() && !decision.exclude()
                                && !status.issues().isEmpty() && !ReconciliationImports.isPositionStatement(file)
                                && ReconciliationEvidence.printsBookingType(text, role.toUpperCase(Locale.ROOT)))
                {
                    String currency = entry.path("currency").asText();
                    if (currency.matches("[A-Z]{3}") && text.toUpperCase(Locale.ROOT).contains(currency))
                    {
                        BigDecimal shares = null;
                        if ("buy".equals(role) || "sell".equals(role))
                        {
                            var encodedShares = entry.path("shares").asText();
                            if (!encodedShares.matches("[0-9]{1,16}(?:\\.[0-9]{1,8})?") || !text.contains(identifier) || identifier.isBlank())
                                continue;
                            shares = new BigDecimal(encodedShares);
                            var quantity = shares;
                            if (ReconciliationDocument.amounts(text, text.contains(",")).stream()
                                            .noneMatch(value -> value.compareTo(quantity) == 0)
                                            || !text.toLowerCase(Locale.ROOT).matches(".*(?:buy|kauf|sell|verkauf).*"))
                                continue;
                        }
                        if (!identifier.isBlank() && !text.contains(identifier))
                            continue;
                        var action = ReconciliationEvidence.bankDraft(client, status, ref, date, amount,
                                        role.toUpperCase(Locale.ROOT), currency, identifier, shares);
                        if (action != null && drafts.add(action))
                            run.aiFiles.add(file.id());
                    }
                }
                else if ("BALANCE".equals(kind) && dateOnLine && status.accountId() != null
                                && text.toLowerCase(Locale.ROOT).matches(".*(?:kontostand|endsaldo|closing balance|cashkonto).*")
                                && ReconciliationDocument.amounts(text, text.contains(",")).getLast().compareTo(amount) == 0)
                {
                    controls.add(new Control(status.accountId(), null, date, amount.toPlainString(), ref));
                    run.aiFiles.add(file.id());
                }
                else if ("POSITION".equals(kind) && status.portfolioId() != null
                                && identifier.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]")
                                && file.lines().stream().anyMatch(line -> Math.abs(line.number() - ref.line()) <= 2
                                                && line.text().contains(identifier))
                                && (dateOnLine || file.lines().stream().limit(15)
                                                .anyMatch(line -> ReconciliationDocument.dates(line.text()).contains(date))))
                {
                    controls.add(new Control(status.portfolioId(), identifier, date, amount.toPlainString(), ref));
                    run.aiFiles.add(file.id());
                }
            }
            catch (IllegalArgumentException | java.time.DateTimeException e)
            {
                // Unusable or ungrounded suggestions leave the local workflow available.
            }
        }
        run.decisions = new Decisions(List.copyOf(decisions.values()), run.decisions.controls(), run.decisions.actions(),
                        run.decisions.approvedSpinOffs());
        run.aiControls = List.copyOf(controls);
        run.aiActions = List.copyOf(drafts);
        run.aiStatements = Map.copyOf(statements);
    }

    private static boolean labelInLine(String label, String text)
    {
        String filtered = ReconciliationDocument.minimized(label).toLowerCase(Locale.ROOT);
        return filtered.length() >= 3 && ReconciliationDocument.minimized(text).toLowerCase(Locale.ROOT).contains(filtered);
    }

    private View view(Run run)
    {
        return new View(run.id, run.expiresAt, bookings.options(run.workspace),
                        run.files.values().stream().map(ReconciliationDocument::info).toList(), run.status,
                        run.decisions, run.proposal, run.result, run.amountEdits.entrySet().stream()
                                        .map(entry -> new AmountEdit(entry.getKey(), entry.getValue().source())).toList());
    }

    private Run run(UUID workspace, UUID id)
    {
        access.currentVersion(workspace.toString());
        var run = runs.get(id);
        if (run == null || !run.workspace.equals(workspace) || !run.owner.equals(WorkspaceService.currentUserId()))
            throw new ResourceNotFoundException("Reconciliation not found");
        return run;
    }

    private void requireActive(Run run)
    {
        if (runs.get(run.id) != run || !Instant.now().isBefore(run.expiresAt))
            throw new ResourceNotFoundException("Reconciliation expired");
    }

    private void editable(Run run)
    {
        requireActive(run);
        if (run.result != null)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This reconciliation was already saved");
    }

    private static ReconciliationDocument file(Run run, String fileId)
    {
        var file = run.files.get(fileId);
        if (file == null)
            throw new IllegalArgumentException("Unknown reference document");
        return file;
    }

    private static void source(Run run, Source source)
    {
        if (source == null || source.line() < 0 || source.line() > 0 && file(run, source.fileId()).line(source.line()) == null)
            throw new IllegalArgumentException("Select a valid reference document and source line");
        file(run, source.fileId());
    }

}
