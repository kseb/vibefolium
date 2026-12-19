package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.fasterxml.jackson.databind.ObjectMapper;

import name.abuchen.portfolio.headless.ApiDtos.CsvImportProfile;
import name.abuchen.portfolio.headless.ApiDtos.CsvAmountSemantics;
import name.abuchen.portfolio.headless.ApiDtos.CsvImportPreview;
import name.abuchen.portfolio.headless.ApiDtos.CsvProfileCandidate;
import name.abuchen.portfolio.headless.ApiDtos.CsvProfileColumn;
import name.abuchen.portfolio.headless.ApiDtos.CsvProfileDetection;
import name.abuchen.portfolio.headless.ApiDtos.CsvProfileUpdateRequest;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;

@Service
public class CsvImportProfileService
{
    private static final Logger LOG = LoggerFactory.getLogger(CsvImportProfileService.class);
    private static final int STORAGE_VERSION = 2;
    private static final double AUTO_SELECT_THRESHOLD = 0.90;
    private static final double AUTO_SELECT_MARGIN = 0.10;

    private final PortfolioDocumentService documents;
    private final DatabaseCsvWorkspaceAccess databaseWorkspaces;
    private final CsvImportService csvImports;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Path configDirectory;
    private final Path storageFile;
    private final Map<String, StoredProfile> profiles = new LinkedHashMap<>();
    private String storageError;

    @Autowired
    public CsvImportProfileService(PortfolioProperties properties, DatabaseCsvWorkspaceAccess databaseWorkspaces,
                    CsvImportService csvImports, ObjectMapper mapper)
    {
        this(properties, null, databaseWorkspaces, csvImports, mapper, Clock.systemUTC());
    }

    CsvImportProfileService(PortfolioProperties properties, PortfolioDocumentService documents,
                    CsvImportService csvImports, ObjectMapper mapper, Clock clock)
    {
        this(properties, documents, null, csvImports, mapper, clock);
    }

    private CsvImportProfileService(PortfolioProperties properties, PortfolioDocumentService documents,
                    DatabaseCsvWorkspaceAccess databaseWorkspaces, CsvImportService csvImports, ObjectMapper mapper,
                    Clock clock)
    {
        this.documents = documents;
        this.databaseWorkspaces = databaseWorkspaces;
        this.csvImports = csvImports;
        this.mapper = mapper;
        this.clock = clock;
        String configured = properties.dataDirectory() != null ? properties.dataDirectory()
                        : Path.of(System.getProperty("user.home"), ".portfolio-performance-web").toString(); //$NON-NLS-1$ //$NON-NLS-2$
        this.configDirectory = Path.of(configured).toAbsolutePath().normalize().resolve("config"); //$NON-NLS-1$
        this.storageFile = configDirectory.resolve("csv-import-profiles.json"); //$NON-NLS-1$
        load();
    }

    public synchronized List<CsvImportProfile> list(String documentId)
    {
        ensureAvailable();
        Client client = client(documentId);
        return profiles.values().stream().filter(profile -> profile.documentId.equals(documentId))
                        .map(profile -> dto(profile, client))
                        .sorted(Comparator.comparing(CsvImportProfile::name, String.CASE_INSENSITIVE_ORDER)
                                        .thenComparing(CsvImportProfile::id))
                        .toList();
    }

    public synchronized CsvImportProfile get(String documentId, String profileId)
    {
        ensureAvailable();
        StoredProfile profile = find(documentId, profileId);
        return dto(profile, client(documentId));
    }

    public synchronized CsvImportProfile createFromSession(String documentId, String name, String sessionId)
    {
        ensureAvailable();
        String validatedName = validateName(documentId, null, name);
        CsvImportService.ProfileConfiguration configuration = csvImports.profileConfiguration(documentId, sessionId);
        Instant now = clock.instant();
        var profile = new StoredProfile(UUID.randomUUID().toString(), documentId, validatedName,
                        configuration.importType(), configuration.amountSemantics(), configuration.skipRows(),
                        configuration.skipTrailingRows(),
                        configuration.delimiter(),
                        configuration.accountId(), configuration.portfolioId(), configuration.columns(),
                        configuration.expectedHeaders(), configuration.expectedColumnCount(), null, now, now);
        profiles.put(profile.id, profile);
        persistOrRollback(profile.id, null);
        return dto(profile, client(documentId));
    }

    public synchronized CsvImportProfile update(String documentId, String profileId, CsvProfileUpdateRequest request)
    {
        ensureAvailable();
        StoredProfile existing = find(documentId, profileId);
        if (request == null)
            throw error(HttpStatus.BAD_REQUEST, "CSV profile configuration is required"); //$NON-NLS-1$
        int skipRows = parseSkipRows(request.skipRows());
        int skipTrailingRows = request.skipTrailingRows() == null ? existing.skipTrailingRows
                        : parseSkipRows(request.skipTrailingRows());
        List<CsvProfileColumn> columns = validateColumns(request.columns());
        String name = validateName(documentId, profileId, request.name());
        var updated = new StoredProfile(existing.id, existing.documentId, name,
                        requireText(request.importType(), "Import type is required"),
                        semantics(request.amountSemantics() != null ? request.amountSemantics()
                                        : existing.amountSemantics),
                        skipRows, //$NON-NLS-1$
                        skipTrailingRows,
                        validateDelimiter(request.delimiter()), blankToNull(request.targetAccountId()),
                        blankToNull(request.targetPortfolioId()), columns, expectedHeaders(existing, columns),
                        expectedColumnCount(existing, columns), validateFileNamePattern(request.fileNamePattern()),
                        existing.createdAt, clock.instant());
        profiles.put(profileId, updated);
        persistOrRollback(profileId, existing);
        return dto(updated, client(documentId));
    }

    public synchronized CsvImportProfile updateFromSession(String documentId, String profileId, String name,
                    String sessionId)
    {
        ensureAvailable();
        StoredProfile existing = find(documentId, profileId);
        CsvImportService.ProfileConfiguration configuration = csvImports.profileConfiguration(documentId, sessionId);
        String validatedName = validateName(documentId, profileId, name != null ? name : existing.name);
        var updated = new StoredProfile(existing.id, existing.documentId, validatedName,
                        configuration.importType(), configuration.amountSemantics(), configuration.skipRows(),
                        configuration.skipTrailingRows(),
                        configuration.delimiter(),
                        configuration.accountId(), configuration.portfolioId(), configuration.columns(),
                        configuration.expectedHeaders(), configuration.expectedColumnCount(),
                        existing.fileNamePattern, existing.createdAt, clock.instant());
        profiles.put(profileId, updated);
        persistOrRollback(profileId, existing);
        return dto(updated, client(documentId));
    }

    public synchronized void delete(String documentId, String profileId)
    {
        ensureAvailable();
        StoredProfile existing = find(documentId, profileId);
        profiles.remove(profileId);
        persistOrRollback(profileId, existing);
    }

    synchronized void deleteForWorkspaces(Set<String> workspaceIds) throws IOException
    {
        ensureAvailable();
        var previous = new LinkedHashMap<>(profiles);
        if (!profiles.values().removeIf(profile -> workspaceIds.contains(profile.documentId)))
            return;
        try
        {
            persist();
        }
        catch (IOException | RuntimeException e)
        {
            profiles.clear();
            profiles.putAll(previous);
            throw e;
        }
    }

    public synchronized CsvImportProfile profileForApply(String documentId, String profileId)
    {
        return get(documentId, profileId);
    }

    public synchronized CsvImportPreview uploadAndDetect(String documentId, MultipartFile file)
    {
        CsvImportPreview uploaded = csvImports.upload(documentId, file);
        return detectAndApply(documentId, uploaded.importSessionId());
    }

    public synchronized CsvImportPreview detectAndApply(String documentId, String sessionId)
    {
        ensureAvailable();
        var file = csvImports.batchData(documentId, sessionId);
        CsvImportPreview uploaded = file.preview();
        Client client = client(documentId);
        List<ScoredProfile> scored = profiles.values().stream()
                        .filter(profile -> profile.documentId.equals(documentId))
                        .filter(profile -> !CsvImportService.isCoreFormat(profile.importType))
                        .map(profile -> score(profile, client, sessionId)).sorted(Comparator
                                        .comparingDouble(ScoredProfile::confidence).reversed()
                                        .thenComparing(candidate -> candidate.profile.name,
                                                        String.CASE_INSENSITIVE_ORDER)
                                        .thenComparing(candidate -> candidate.profile.id))
                        .toList();
        List<CsvProfileCandidate> candidates = scored.stream().map(ScoredProfile::dto).toList();
        List<ScoredProfile> compatible = scored.stream().filter(candidate -> candidate.compatible).toList();
        if (compatible.isEmpty())
            return detection(documentId, sessionId, new CsvProfileDetection("NO_MATCH", null, null, candidates)); //$NON-NLS-1$

        ScoredProfile best = compatible.getFirst();
        double second = compatible.size() > 1 ? compatible.get(1).confidence : 0;
        if (best.confidence >= AUTO_SELECT_THRESHOLD && best.confidence - second >= AUTO_SELECT_MARGIN
                        && matchesDetectedAccount(file, client, best.profile.targetAccountId))
        {
            CsvProfileDetection selected = new CsvProfileDetection("AUTO_SELECTED", best.profile.id, //$NON-NLS-1$
                            best.confidence, candidates);
            csvImports.setProfileDetection(documentId, sessionId, selected);
            CsvImportPreview applied = csvImports.applyProfile(documentId, sessionId, dto(best.profile, client));
            if (applied.errorCount() == 0)
                return applied;
            csvImports.restore(documentId, sessionId, uploaded);
            return detection(documentId, sessionId,
                            new CsvProfileDetection("SUGGESTED", null, best.confidence, candidates)); //$NON-NLS-1$
        }
        String status = compatible.size() > 1 && best.confidence - second < AUTO_SELECT_MARGIN
                        ? "AMBIGUOUS" : "SUGGESTED"; //$NON-NLS-1$ //$NON-NLS-2$
        return detection(documentId, sessionId,
                        new CsvProfileDetection(status, null, best.confidence, candidates));
    }

    private static boolean matchesDetectedAccount(CsvImportService.BatchFileData file, Client client, String savedAccountId)
    {
        String detectedAccountId = file.preview().accountId();
        if (detectedAccountId != null)
            return detectedAccountId.equals(savedAccountId);
        return savedAccountId == null || client.getActiveAccounts().stream()
                        .filter(account -> savedAccountId.equals(account.getUUID()))
                        .anyMatch(account -> CsvTargetMatcher.matchesAccountSubtype(file.fileName(), file.automatic(), account));
    }

    private CsvImportPreview detection(String documentId, String sessionId, CsvProfileDetection detection)
    {
        csvImports.setProfileDetection(documentId, sessionId, detection);
        return csvImports.batchData(documentId, sessionId).preview();
    }

    private ScoredProfile score(StoredProfile profile, Client client, String sessionId)
    {
        CsvImportService.CsvStructure structure = csvImports.structure(profile.documentId, sessionId,
                        profile.skipRows, profile.delimiter);
        List<String> headers = structure.headers();
        var available = headerIdentities(headers);
        var matched = new ArrayList<String>();
        var missing = new ArrayList<String>();
        for (CsvProfileColumn column : safeColumns(profile))
        {
            String identity = identity(column.sourceHeader(), column.headerOccurrence());
            if (available.contains(identity))
                matched.add(column.sourceHeader());
            else
                missing.add(column.sourceHeader());
        }
        boolean targetAvailable = targetAvailable(profile, client);
        if (!targetAvailable)
            missing.add("saved target account/portfolio"); //$NON-NLS-1$
        boolean columnsCompatible = safeColumns(profile).stream().allMatch(column -> available
                        .contains(identity(column.sourceHeader(), column.headerOccurrence())));
        boolean compatible = columnsCompatible && !safeColumns(profile).isEmpty();
        boolean delimiterMatch = profile.delimiter.equals(structure.detectedDelimiter());
        List<String> expected = safeExpectedHeaders(profile);
        boolean allExpected = !expected.isEmpty() && available.containsAll(headerIdentities(expected));
        boolean countMatch = profile.expectedColumnCount > 0 && profile.expectedColumnCount == headers.size();
        boolean filenameMatch = matchesGlob(profile.fileNamePattern,
                        csvImports.batchData(profile.documentId, sessionId).fileName());
        double confidence = compatible ? 0.65 + (allExpected ? 0.10 : 0)
                        + (delimiterMatch ? 0.15 : 0) + (countMatch ? 0.05 : 0) + (filenameMatch ? 0.05 : 0) : 0;
        confidence = Math.round(Math.min(1, confidence) * 100.0) / 100.0;
        if (delimiterMatch)
            matched.add("delimiter '" + profile.delimiter + "'"); //$NON-NLS-1$ //$NON-NLS-2$
        matched.add("skipRows = " + profile.skipRows); //$NON-NLS-1$
        matched.add("skipTrailingRows = " + profile.skipTrailingRows); //$NON-NLS-1$
        String level = !compatible ? "INCOMPATIBLE" : confidence >= AUTO_SELECT_THRESHOLD //$NON-NLS-1$
                        ? "STRONG_MATCH" : "POSSIBLE"; //$NON-NLS-1$ //$NON-NLS-2$
        return new ScoredProfile(profile, confidence, compatible, level, List.copyOf(matched),
                        List.copyOf(missing), filenameMatch);
    }

    Path storageFile()
    {
        return storageFile;
    }

    private void load()
    {
        if (!Files.exists(storageFile))
            return;
        try
        {
            Storage storage = mapper.readValue(storageFile.toFile(), Storage.class);
            if ((storage.version != 1 && storage.version != STORAGE_VERSION) || storage.profiles == null)
                throw new IOException("Unsupported CSV profile storage version"); //$NON-NLS-1$
            for (StoredProfile profile : storage.profiles)
            {
                if (profile != null && profile.id != null && profile.documentId != null)
                    profiles.put(profile.id, migrate(profile));
            }
        }
        catch (IOException | RuntimeException e)
        {
            storageError = "CSV import profile storage is malformed; repair or remove the configuration file"; //$NON-NLS-1$
            LOG.error("Unable to read CSV import profile configuration", e); //$NON-NLS-1$
        }
    }

    /**
     * Deterministically migrates a profile persisted with the old account /
     * portfolio import-mode split into the unified model. Old account
     * transaction profiles map directly; old portfolio transaction profiles
     * only need their security-transfer target types renamed because the
     * unified catalog reserves TRANSFER_IN/TRANSFER_OUT for cash transfers.
     */
    private static StoredProfile migrate(StoredProfile profile)
    {
        String importType = profile.importType;
        boolean oldAccount = "account-transaction".equals(importType); //$NON-NLS-1$
        boolean oldPortfolio = "portfolio-transaction".equals(importType); //$NON-NLS-1$
        List<CsvProfileColumn> columns = profile.columns == null ? List.of()
                        : profile.columns.stream().map(column -> oldPortfolio && "type".equals(column.targetField()) //$NON-NLS-1$
                                        ? remapPortfolioTransfers(column) : column).toList();
        return new StoredProfile(profile.id, profile.documentId, profile.name,
                        oldAccount || oldPortfolio ? CsvImportService.UNIFIED_TRANSACTION_EXTRACTOR : profile.importType,
                        semantics(profile.amountSemantics), profile.skipRows, profile.skipTrailingRows,
                        profile.delimiter, profile.targetAccountId, profile.targetPortfolioId, columns,
                        profile.expectedHeaders, profile.expectedColumnCount, profile.fileNamePattern, profile.createdAt,
                        profile.updatedAt);
    }

    private static CsvProfileColumn remapPortfolioTransfers(CsvProfileColumn column)
    {
        List<ApiDtos.CsvTypeMapping> mappings = column.typeMappings() == null ? List.of()
                        : column.typeMappings().stream().map(mapping -> {
                            String targetType = switch (mapping.targetType())
                            {
                                case "TRANSFER_IN" -> "PORTFOLIO_TRANSFER_IN"; //$NON-NLS-1$ //$NON-NLS-2$
                                case "TRANSFER_OUT" -> "PORTFOLIO_TRANSFER_OUT"; //$NON-NLS-1$ //$NON-NLS-2$
                                default -> mapping.targetType();
                            };
                            return new ApiDtos.CsvTypeMapping(targetType, mapping.label(), mapping.csvValue(),
                                            mapping.group());
                        }).toList();
        return new CsvProfileColumn(column.sourceHeader(), column.headerOccurrence(), column.targetField(),
                        column.decimalSeparator(), mappings, column.exactTypeMappings() == null ? List.of()
                            : column.exactTypeMappings().stream().map(mapping -> new ApiDtos.CsvExactTypeMapping(mapping.sourceValue(),
                                            switch (mapping.targetType())
                                            {
                                                case "TRANSFER_IN" -> "PORTFOLIO_TRANSFER_IN";
                                                case "TRANSFER_OUT" -> "PORTFOLIO_TRANSFER_OUT";
                                                default -> mapping.targetType();
                                            })).toList());
    }

    private void persistOrRollback(String id, StoredProfile previous)
    {
        try
        {
            persist();
        }
        catch (IOException e)
        {
            if (previous == null)
                profiles.remove(id);
            else
                profiles.put(id, previous);
            throw error(HttpStatus.INTERNAL_SERVER_ERROR, "CSV import profiles could not be saved"); //$NON-NLS-1$
        }
    }

    private void persist() throws IOException
    {
        Files.createDirectories(configDirectory);
        Path temporary = Files.createTempFile(configDirectory, ".csv-import-profiles-", ".json"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            mapper.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(),
                            new Storage(STORAGE_VERSION, new ArrayList<>(profiles.values())));
            try
            {
                Files.move(temporary, storageFile, StandardCopyOption.ATOMIC_MOVE,
                                StandardCopyOption.REPLACE_EXISTING);
            }
            catch (AtomicMoveNotSupportedException e)
            {
                Files.move(temporary, storageFile, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        finally
        {
            Files.deleteIfExists(temporary);
        }
    }

    private CsvImportProfile dto(StoredProfile profile, Client client)
    {
        Account account = profile.targetAccountId == null ? null : client.getAccounts().stream()
                        .filter(candidate -> profile.targetAccountId.equals(candidate.getUUID())).findFirst().orElse(null);
        Portfolio portfolio = profile.targetPortfolioId == null ? null : client.getPortfolios().stream()
                        .filter(candidate -> profile.targetPortfolioId.equals(candidate.getUUID())).findFirst().orElse(null);
        String status = profile.targetAccountId != null && account == null ? "MISSING_ACCOUNT" //$NON-NLS-1$
                        : profile.targetPortfolioId != null && portfolio == null ? "MISSING_PORTFOLIO" : "ACTIVE"; //$NON-NLS-1$ //$NON-NLS-2$
        return new CsvImportProfile(profile.id, profile.documentId, profile.name, profile.importType,
                        semantics(profile.amountSemantics), profile.skipRows, profile.skipTrailingRows,
                        profile.delimiter, profile.targetAccountId,
                        account != null ? account.getName() : null, account != null ? account.getCurrencyCode() : null,
                        profile.targetPortfolioId, portfolio != null ? portfolio.getName() : null,
                        safeColumns(profile), safeExpectedHeaders(profile), profile.expectedColumnCount,
                        profile.fileNamePattern, status,
                        profile.createdAt, profile.updatedAt);
    }

    private StoredProfile find(String documentId, String profileId)
    {
        StoredProfile profile = profiles.get(profileId);
        if (profile == null || !profile.documentId.equals(documentId))
            throw error(HttpStatus.NOT_FOUND, "CSV import profile was not found for this document"); //$NON-NLS-1$
        return profile;
    }

    private String validateName(String documentId, String profileId, String value)
    {
        String name = requireText(value, "Profile name is required").trim(); //$NON-NLS-1$
        if (name.length() > 100)
            throw error(HttpStatus.BAD_REQUEST, "Profile name must not exceed 100 characters"); //$NON-NLS-1$
        String normalized = name.toLowerCase(Locale.ROOT);
        if (profiles.values().stream().anyMatch(profile -> profile.documentId.equals(documentId)
                        && !profile.id.equals(profileId) && profile.name.toLowerCase(Locale.ROOT).equals(normalized)))
            throw error(HttpStatus.CONFLICT, "A CSV import profile with this name already exists for the document"); //$NON-NLS-1$
        return name;
    }

    private static List<CsvProfileColumn> validateColumns(List<CsvProfileColumn> requested)
    {
        if (requested == null || requested.isEmpty())
            throw error(HttpStatus.BAD_REQUEST, "CSV profile must contain mapped source columns"); //$NON-NLS-1$
        var identities = new HashSet<String>();
        var targets = new HashSet<String>();
        for (CsvProfileColumn column : requested)
        {
            if (column == null || column.sourceHeader() == null || column.headerOccurrence() < 0
                            || column.targetField() == null || column.targetField().isBlank())
                throw error(HttpStatus.BAD_REQUEST, "CSV profile contains an invalid column mapping"); //$NON-NLS-1$
            if (!identities.add(column.sourceHeader() + "\0" + column.headerOccurrence())) //$NON-NLS-1$
                throw error(HttpStatus.BAD_REQUEST, "CSV profile maps the same source column more than once"); //$NON-NLS-1$
            if (!targets.add(column.targetField()))
                throw error(HttpStatus.BAD_REQUEST, "CSV profile maps the same PP field more than once"); //$NON-NLS-1$
        }
        return List.copyOf(requested);
    }

    private static int parseSkipRows(BigDecimal value)
    {
        if (value == null)
            throw error(HttpStatus.BAD_REQUEST, "skipRows is required"); //$NON-NLS-1$
        try
        {
            int answer = value.intValueExact();
            if (answer < 0)
                throw error(HttpStatus.BAD_REQUEST, "skipRows must be zero or greater"); //$NON-NLS-1$
            return answer;
        }
        catch (ArithmeticException e)
        {
            throw error(HttpStatus.BAD_REQUEST, "skipRows must be an integer"); //$NON-NLS-1$
        }
    }

    private static String validateDelimiter(String value)
    {
        if (value != null && (value.equals(",") || value.equals(";") || value.equalsIgnoreCase("TAB"))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            return value.equalsIgnoreCase("TAB") ? "TAB" : value; //$NON-NLS-1$ //$NON-NLS-2$
        throw error(HttpStatus.BAD_REQUEST, "CSV delimiter must be comma, semicolon, or TAB"); //$NON-NLS-1$
    }

    private static String requireText(String value, String message)
    {
        if (value == null || value.isBlank())
            throw error(HttpStatus.BAD_REQUEST, message);
        return value;
    }

    private static String blankToNull(String value)
    {
        return value == null || value.isBlank() ? null : value;
    }

    private static String validateFileNamePattern(String value)
    {
        String pattern = blankToNull(value);
        if (pattern != null && pattern.length() > 150)
            throw error(HttpStatus.BAD_REQUEST, "Filename pattern must not exceed 150 characters"); //$NON-NLS-1$
        return pattern;
    }

    private static List<String> expectedHeaders(StoredProfile existing, List<CsvProfileColumn> columns)
    {
        return existing.expectedHeaders != null && !existing.expectedHeaders.isEmpty()
                        ? existing.expectedHeaders : columns.stream().map(CsvProfileColumn::sourceHeader).toList();
    }

    private static int expectedColumnCount(StoredProfile existing, List<CsvProfileColumn> columns)
    {
        return existing.expectedColumnCount > 0 ? existing.expectedColumnCount : columns.size();
    }

    private static List<CsvProfileColumn> safeColumns(StoredProfile profile)
    {
        return profile.columns != null ? List.copyOf(profile.columns) : List.of();
    }

    private static List<String> safeExpectedHeaders(StoredProfile profile)
    {
        return profile.expectedHeaders != null && !profile.expectedHeaders.isEmpty() ? List.copyOf(profile.expectedHeaders)
                        : safeColumns(profile).stream().map(CsvProfileColumn::sourceHeader).toList();
    }

    private static Set<String> headerIdentities(List<String> headers)
    {
        var occurrences = new java.util.HashMap<String, Integer>();
        var answer = new HashSet<String>();
        for (String header : headers)
            answer.add(identity(header, occurrences.merge(header, 1, Integer::sum) - 1));
        return answer;
    }

    private static String identity(String header, int occurrence)
    {
        return header + "\0" + occurrence; //$NON-NLS-1$
    }

    private static boolean targetAvailable(StoredProfile profile, Client client)
    {
        boolean account = profile.targetAccountId == null || client.getAccounts().stream()
                        .anyMatch(candidate -> profile.targetAccountId.equals(candidate.getUUID()));
        boolean portfolio = profile.targetPortfolioId == null || client.getPortfolios().stream()
                        .anyMatch(candidate -> profile.targetPortfolioId.equals(candidate.getUUID()));
        return account && portfolio;
    }

    private static boolean matchesGlob(String pattern, String fileName)
    {
        if (pattern == null || fileName == null)
            return false;
        int p = 0, f = 0, star = -1, mark = -1;
        String glob = pattern.toLowerCase(Locale.ROOT);
        String name = fileName.toLowerCase(Locale.ROOT);
        while (f < name.length())
        {
            if (p < glob.length() && (glob.charAt(p) == '?' || glob.charAt(p) == name.charAt(f)))
            {
                p++;
                f++;
            }
            else if (p < glob.length() && glob.charAt(p) == '*')
            {
                star = p++;
                mark = f;
            }
            else if (star >= 0)
            {
                p = star + 1;
                f = ++mark;
            }
            else
                return false;
        }
        while (p < glob.length() && glob.charAt(p) == '*')
            p++;
        return p == glob.length();
    }

    private void ensureAvailable()
    {
        if (storageError != null)
            throw error(HttpStatus.SERVICE_UNAVAILABLE, storageError);
    }

    private Client client(String workspaceId)
    {
        return databaseWorkspaces != null ? databaseWorkspaces.currentClient(workspaceId)
                        : documents.getClient(workspaceId);
    }

    private static CsvProfileException error(HttpStatus status, String message)
    {
        return new CsvProfileException(status, message);
    }

    private record Storage(int version, List<StoredProfile> profiles)
    {
    }

    private static CsvAmountSemantics semantics(CsvAmountSemantics value)
    {
        return value != null ? value : CsvAmountSemantics.AMOUNT_IS_FINAL;
    }

    private record StoredProfile(String id, String documentId, String name, String importType,
                    CsvAmountSemantics amountSemantics, int skipRows,
                    int skipTrailingRows, String delimiter, String targetAccountId, String targetPortfolioId,
                    List<CsvProfileColumn> columns, List<String> expectedHeaders, int expectedColumnCount,
                    String fileNamePattern, Instant createdAt, Instant updatedAt)
    {
    }

    private record ScoredProfile(StoredProfile profile, double confidence, boolean compatible,
                    String compatibility, List<String> matched, List<String> missing, boolean fileNameMatched)
    {
        CsvProfileCandidate dto()
        {
            return new CsvProfileCandidate(profile.id, profile.name, confidence, compatibility, matched, missing,
                            fileNameMatched);
        }
    }
}
