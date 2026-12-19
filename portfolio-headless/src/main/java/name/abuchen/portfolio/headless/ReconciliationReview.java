package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.ReconciliationModel.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import name.abuchen.portfolio.model.AccountTransaction;

@SuppressWarnings("nls")
final class ReconciliationReview
{
    static final int PACKET_ROWS = 30;
    private static final int MAX_PACKET_CHARS = 32_000;
    private static final Set<String> CHARGES = Set.of("TAXES", "TAX_REFUND", "FEES", "FEES_REFUND");
    private static final Pattern TERMS = Pattern.compile(
                    "(?iu)\\b(?:tax[ _-]optimi[sz]ation|tax refund|tax adjustment|tax component|fee component|withholding tax|tax charge|fee refund|reversal|cancellation|steuerkorrektur|steuerbestandteil|gebührenbestandteil|storno)\\b");
    private static final Pattern SENSITIVE = Pattern.compile(
                    "(?iu)\\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\b|[\\w.+-]+@[\\w.-]+\\.[a-z]{2,}|(?<![0-9])\\+(?:[0-9][ /().-]*){7,15}(?![0-9])");
    private static final Pattern COMPONENT = Pattern.compile(
                    "(?iu)\\b(?:tax component|fee component|steuerbestandteil|gebührenbestandteil)\\b");

    record Row(Source source, String account, String currency, String type, BigDecimal cash, BigDecimal charge,
                    boolean tax, BigDecimal attachedTax, BigDecimal attachedFee, Instant timestamp,
                    Set<String> references, boolean explicitComponent, boolean duplicate, ReviewRow view) {}
    record Omission(String id, Source source, String account, String currency, String type, BigDecimal amount, String existingId,
                    boolean automatic)
    {
        boolean existing() { return existingId != null; }
    }

    record Group(ReviewGroup wire, List<Omission> omissions) {}
    record Finding(Group group, Source cited, String interpretation) {}
    record Evaluation(List<Finding> findings, int reviewed, int escalated, int failed, long input, long output, long millis) {}

    private ReconciliationReview()
    {
    }

    static List<Group> groups(UUID runId, Map<String, ReconciliationDocument> files,
                    List<FileStatus> status, List<ReconciliationImports.CsvReviewItem> items, Set<Source> unresolved,
                    List<Change> changes, Map<String, ReconciliationChanges.Leg> original)
    {
        var statuses = new HashMap<String, FileStatus>();
        status.forEach(file -> statuses.put(file.fileId(), file));
        var seeds = new LinkedHashSet<>(unresolved);
        var added = new LinkedHashSet<Source>();
        var draftBySource = new LinkedHashMap<Source, BookingModel.Draft>();
        changes.stream().filter(change -> change.source() != null && change.source().line() > 0).forEach(change -> {
            seeds.add(change.source());
            if (change.after() != null)
                draftBySource.putIfAbsent(change.source(), change.after());
            if (change.before() == null && change.after() != null)
                added.add(change.source());
        });

        var rows = new LinkedHashMap<Source, Row>();
        for (var entry : items)
            rows.computeIfAbsent(entry.source(), source -> row(runId, files.get(source.fileId()), statuses.get(source.fileId()),
                            source, entry.item(), null));
        for (var source : seeds)
        {
            var file = files.get(source.fileId());
            if (file != null && file.line(source.line()) != null)
                rows.computeIfAbsent(source, ref -> row(runId, file, statuses.get(source.fileId()), ref, null,
                                draftBySource.get(ref)));
        }

        // A charge-only row is a candidate for comparison, never evidence by itself
        // that a transfer occurred or that another row contains the same charge.
        var linked = new HashMap<Source, Set<Source>>();
        for (var row : rows.values())
        {
            if (row.account == null || !CHARGES.contains(row.type) || !chargeOnly(row)
                            && (row.cash == null || row.cash.signum() == 0))
                continue;
            for (var other : rows.values())
            {
                if (related(row, other))
                {
                    linked.computeIfAbsent(row.source, key -> new LinkedHashSet<>()).add(other.source);
                    linked.computeIfAbsent(other.source, key -> new LinkedHashSet<>()).add(row.source);
                }
            }
        }

        var groups = new ArrayList<Group>();
        var included = new LinkedHashSet<Source>();
        for (var source : seeds)
        {
            if (!rows.containsKey(source) || !included.add(source))
                continue;
            var queue = new java.util.ArrayDeque<Source>();
            var members = new ArrayList<Row>();
            queue.add(source);
            while (!queue.isEmpty())
            {
                var current = queue.removeFirst();
                members.add(rows.get(current));
                for (var neighbour : linked.getOrDefault(current, Set.of()))
                    if (included.add(neighbour))
                        queue.addLast(neighbour);
            }
            members.sort(java.util.Comparator.comparing(row -> !chargeOnly(row)));
            var omissions = new ArrayList<Omission>();
            if (members.size() == 2)
            {
                var row = members.getFirst();
                var other = members.getLast();
                boolean proof = chargeOnly(row) && row.explicitComponent && sharedReference(row, other)
                                && attached(row, other) && draftBySource.containsKey(other.source);
                addOmission(omissions, row, added, original, proof);
                if (opposite(row, other))
                    addOmission(omissions, other, added, original, false);
            }
            groups.add(group(members, members.size() > 1, omissions));
        }
        return List.copyOf(groups);
    }

    private static Group group(List<Row> rows, boolean conflicting, List<Omission> omissions)
    {
        return new Group(new ReviewGroup(id(rows.getFirst().source), rows.stream().map(Row::view).toList(), conflicting),
                        List.copyOf(omissions));
    }

    private static boolean chargeOnly(Row row)
    {
        return row.account != null && CHARGES.contains(row.type) && row.cash != null && row.cash.signum() == 0
                        && row.charge != null && row.charge.signum() != 0;
    }

    private static boolean related(Row charge, Row other)
    {
        if (charge.source.equals(other.source) || !Objects.equals(charge.account, other.account)
                        || charge.currency == null || !charge.currency.equals(other.currency))
            return false;
        if (chargeOnly(charge) && attached(charge, other))
            return sharedReference(charge, other);
        return opposite(charge, other) && (sharedReference(charge, other) || sameMoment(charge.timestamp, other.timestamp));
    }

    private static boolean opposite(Row charge, Row other)
    {
        var first = chargeOnly(charge) ? charge.charge : charge.cash;
        var second = chargeOnly(other) ? other.charge : other.cash;
        if (first == null || second == null || first.signum() == 0 || first.compareTo(second.negate()) != 0)
            return false;
        if (charge.type.equals(other.type))
            return false;
        var types = Set.of(charge.type, other.type);
        return types.equals(Set.of("TAXES", "TAX_REFUND")) || types.equals(Set.of("FEES", "FEES_REFUND"));
    }

    private static boolean attached(Row charge, Row other)
    {
        var attached = charge.tax ? other.attachedTax : other.attachedFee;
        return !CHARGES.contains(other.type) && attached != null && attached.compareTo(charge.charge.abs()) == 0;
    }

    private static boolean sharedReference(Row left, Row right)
    {
        return left.references.stream().anyMatch(right.references::contains);
    }

    private static boolean sameMoment(Instant first, Instant second)
    {
        return first != null && second != null && Duration.between(first, second).abs().compareTo(Duration.ofSeconds(1)) < 0;
    }

    private static void addOmission(List<Omission> output, Row row, Set<Source> added,
                    Map<String, ReconciliationChanges.Leg> original, boolean automatic)
    {
        BigDecimal amount = row.cash != null && row.cash.signum() != 0 ? row.cash.abs() : row.charge.abs();
        if (added.contains(row.source))
        {
            output.add(new Omission(id(row.source), row.source, row.account, row.currency, row.type, amount, null, automatic));
            return;
        }
        if (!row.duplicate)
            return;
        var matches = original.entrySet().stream().filter(e -> matches(e.getValue(), row.account, row.currency, row.type, amount))
                        .filter(e -> {
                            var tx = e.getValue().pair().getTransaction();
                            return row.timestamp != null && row.timestamp.equals(tx.getDateTime().toInstant(ZoneOffset.UTC))
                                            || ReconciliationEvidence.bankIds(tx.getNote()).stream().anyMatch(row.references::contains);
                        }).limit(2).toList();
        if (matches.size() == 1)
            output.add(new Omission(id(row.source), row.source, row.account, row.currency, row.type, amount,
                            matches.getFirst().getKey(), false));
    }

    static String transaction(Omission omission, Map<String, ReconciliationChanges.Leg> legs, Map<String, Source> evidence,
                    Set<String> existing)
    {
        if (omission.existing())
            return matches(legs.get(omission.existingId), omission.account, omission.currency, omission.type, omission.amount)
                            ? omission.existingId : null;
        var matches = legs.entrySet().stream().filter(e -> !existing.contains(e.getKey())
                        && omission.source.equals(evidence.get(e.getKey()))
                        && matches(e.getValue(), omission.account, omission.currency, omission.type, omission.amount)).limit(2).toList();
        return matches.size() == 1 ? matches.getFirst().getKey() : null;
    }

    private static boolean matches(ReconciliationChanges.Leg leg, String account, String currency, String type, BigDecimal amount)
    {
        return leg != null && leg.pair().getTransaction() instanceof AccountTransaction tx && tx.getCrossEntry() == null
                        && account.equals(leg.draft().accountId()) && currency.equals(leg.draft().currency()) && type.equals(leg.draft().type())
                        && amount.compareTo(new BigDecimal(leg.draft().amount())) == 0;
    }

    private static Row row(UUID runId, ReconciliationDocument file, FileStatus status, Source source,
                    ApiDtos.CsvImportItem item, BookingModel.Draft draft)
    {
        var columns = new ArrayList<String>();
        var cells = new ArrayList<String>();
        var references = new LinkedHashSet<String>();
        BigDecimal cash = null;
        BigDecimal charge = null;
        boolean tax = false;
        boolean explicitComponent = false;
        Instant timestamp = null;
        if (file.csv() != null && file.csv().headerRecord() > 0)
        {
            var report = file.csv();
            var headers = report.records().get(report.headerRecord() - 1).cells();
            var values = report.records().get(source.line() - 1).cells();
            var roles = new HashMap<Integer, String>();
            report.fields().forEach(field -> roles.putIfAbsent(field.columnIndex(), field.canonicalField()));
            if (status != null)
                status.columns().stream().filter(column -> !ImportedItemSupport.blank(column.targetField()))
                                .forEach(column -> roles.put(column.columnIndex(), column.targetField()));
            for (int i = 0; i < Math.max(headers.size(), values.size()); i++)
            {
                String role = roles.getOrDefault(i, "");
                String raw = i < values.size() ? values.get(i) : "";
                String header = i < headers.size()
                                ? ReconciliationDocument.minimized(SENSITIVE.matcher(headers.get(i)).replaceAll("")) : "";
                columns.add(role.isBlank() ? header : role + (header.isBlank() ? "" : " (" + header + ")"));
                if (Set.of("sourceReference", "note", "description").contains(role))
                    references.addAll(ReconciliationEvidence.bankIds(raw));
                if ("sourceReference".equals(role) && raw.matches("[A-Za-z0-9/-]{8,100}"))
                    references.add(raw.toLowerCase(Locale.ROOT));
                if (Set.of("tradeDateTime", "date").contains(role) && instant(raw) != null)
                    timestamp = instant(raw);
                if (Set.of("value", "amount").contains(role))
                    cash = CsvImportService.parseDecimal(raw);
                if (Set.of("taxes", "tax", "fees", "fee").contains(role))
                {
                    var value = CsvImportService.parseDecimal(raw);
                    if (value != null && value.signum() != 0)
                    {
                        if (charge != null)
                            charge = BigDecimal.ZERO; // More than one independent component is ambiguous.
                        else
                            charge = value;
                        tax = "taxes".equals(role) || "tax".equals(role);
                    }
                }
                if (Set.of("note", "description", "type", "sourceType").contains(role))
                    explicitComponent |= COMPONENT.matcher(raw).find();
                cells.add(masked(runId, role, raw));
            }
        }
        else
        {
            columns.add("Document line");
            cells.add(masked(runId, "description", file.line(source.line()).text()));
        }
        var bookings = new ArrayList<String>();
        if (item != null && item.amount() != null)
        {
            bookings.add(item.status() + " " + item.transactionType() + " " + item.amount().amount() + " "
                            + item.amount().currency());
        }
        else if (draft != null)
        {
            bookings.add(draft.type() + " " + draft.amount() + " " + draft.currency());
        }
        return new Row(source, item == null ? null : item.accountId(),
                        item == null || item.amount() == null ? null : item.amount().currency(),
                        item == null || item.transactionType() == null ? "" : item.transactionType(), cash, charge, tax,
                        item == null || item.taxes() == null ? null : item.taxes().amount(),
                        item == null || item.fees() == null ? null : item.fees().amount(), timestamp, Set.copyOf(references),
                        explicitComponent, item != null && "DUPLICATE".equals(item.status()),
                        new ReviewRow(source, scope(runId, item == null ? draft == null ? null : draft.accountId() : item.accountId()),
                                        List.copyOf(columns), List.copyOf(cells), List.copyOf(bookings)));
    }

    private static Instant instant(String value)
    {
        try
        {
            return OffsetDateTime.parse(value).toInstant();
        }
        catch (java.time.format.DateTimeParseException e)
        {
            return null;
        }
    }

    private static String masked(UUID runId, String role, String value)
    {
        if (value.isBlank())
            return "";
        if ("sourceReference".equals(role))
            return "ref-" + UUID.nameUUIDFromBytes((runId + value).getBytes(StandardCharsets.UTF_8));
        if (Set.of("tradeDateTime", "date").contains(role) && instant(value) != null)
            return value;
        if (!Set.of("value", "amount", "taxes", "tax", "fees", "fee", "price", "shares", "grossAmount",
                        "gross", "originalAmount", "exchangeRate", "date", "tradeDateTime", "bookingDate", "valueDate",
                        "currency", "isin", "wkn", "note", "description", "type", "sourceType", "category").contains(role))
            return "[redacted]";
        if ("wkn".equals(role) && value.matches("(?i)[a-z0-9]{6}") || "isin".equals(role)
                        && value.matches("(?i)[a-z]{2}[a-z0-9]{9}[0-9]"))
            return value;
        String cleaned = SENSITIVE.matcher(value).replaceAll("");
        String safe = ReconciliationDocument.minimized(cleaned);
        String terms = TERMS.matcher(cleaned).results().map(java.util.regex.MatchResult::group).distinct()
                        .collect(java.util.stream.Collectors.joining(" "));
        String result = (safe + " " + terms).strip();
        return result.isEmpty() ? "[redacted]" : result.substring(0, Math.min(600, result.length()));
    }

    static List<List<ReviewGroup>> packets(List<ReviewGroup> groups)
    {
        var packets = new ArrayList<List<ReviewGroup>>();
        var packet = new ArrayList<ReviewGroup>();
        int rows = 0;
        int chars = 0;
        for (var group : groups)
        {
            int length = group.rows().stream().mapToInt(row -> row.columns().stream().mapToInt(String::length).sum()
                            + row.cells().stream().mapToInt(String::length).sum()).sum();
            if (!packet.isEmpty() && (rows + group.rows().size() > PACKET_ROWS || chars + length > MAX_PACKET_CHARS))
            {
                packets.add(List.copyOf(packet));
                packet.clear();
                rows = 0;
                chars = 0;
            }
            packet.add(group);
            rows += group.rows().size();
            chars += length;
        }
        if (!packet.isEmpty())
            packets.add(List.copyOf(packet));
        return List.copyOf(packets);
    }

    static Evaluation evaluate(ReconciliationAi ai, List<Group> groups, List<ReviewBalance> balances,
                    boolean strongerAvailable, boolean strongerForAll)
    {
        long started = System.nanoTime();
        var byId = new LinkedHashMap<String, Group>();
        groups.forEach(group -> byId.put(group.wire.id(), group));
        var findings = new LinkedHashMap<String, Finding>();
        var first = reviewPass(ai, groups, balances, strongerForAll, byId, findings);
        var conflicts = groups.stream().filter(group -> first.completed.contains(group.wire.id()))
                        .filter(group -> {
                            var finding = findings.get(group.wire.id());
                            boolean proved = finding != null && "COMPONENT".equals(finding.interpretation)
                                            && group.omissions.stream().anyMatch(omission -> omission.automatic
                                                            && omission.source.equals(finding.cited));
                            return group.wire.conflicting() && !proved
                                            || finding != null && ("UNRESOLVED".equals(finding.interpretation)
                                                            || group.omissions.isEmpty() && !"SEPARATE".equals(finding.interpretation));
                        }).toList();
        var second = strongerAvailable && !strongerForAll
                        ? reviewPass(ai, conflicts, balances, true, byId, findings) : new Pass(Set.of(), 0, 0, 0);
        groups.stream().filter(group -> group.wire.conflicting() && first.completed.contains(group.wire.id()))
                        .forEach(group -> findings.putIfAbsent(group.wire.id(),
                                        new Finding(group, group.wire.rows().getFirst().source(), "UNRESOLVED")));
        return new Evaluation(List.copyOf(findings.values()), first.completed.size(), second.completed.size(),
                        first.failed + second.failed, first.input + second.input, first.output + second.output,
                        Duration.ofNanos(System.nanoTime() - started).toMillis());
    }

    private record Pass(Set<String> completed, int failed, long input, long output) {}

    private static Pass reviewPass(ReconciliationAi ai, List<Group> groups, List<ReviewBalance> balances, boolean stronger,
                    Map<String, Group> byId, Map<String, Finding> findings)
    {
        if (groups.isEmpty())
            return new Pass(Set.of(), 0, 0, 0);
        var packets = packets(groups.stream().map(Group::wire).toList());
        var completed = new LinkedHashSet<String>();
        int failed = 0;
        long input = 0;
        long output = 0;
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(Math.min(packets.size(), 3)))
        {
            var requests = packets.stream().map(packet -> workers.submit(() -> ai.review(packet, balances, stronger))).toList();
            for (int i = 0; i < packets.size(); i++)
            {
                var packet = packets.get(i);
                try
                {
                    var response = requests.get(i).get();
                    input += response.inputTokens();
                    output += response.outputTokens();
                    if (!response.complete())
                    {
                        failed += packet.size();
                        continue;
                    }
                    var permitted = new LinkedHashSet<String>();
                    packet.forEach(group -> permitted.add(group.id()));
                    completed.addAll(permitted);
                    for (var entry : response.findings())
                    {
                        String id = entry.path("groupId").asText();
                        var source = new Source(entry.path("fileId").asText(), entry.path("line").asInt());
                        var group = byId.get(id);
                        var meaning = entry.path("interpretation").asText();
                        if (!permitted.contains(id) || !Set.of("SEPARATE", "COMPONENT", "REVERSAL", "UNRESOLVED").contains(meaning)
                                        || group.wire.rows().stream().noneMatch(row -> row.source().equals(source)))
                            continue;
                        findings.put(id, new Finding(group, source, meaning));
                    }
                }
                catch (java.util.concurrent.ExecutionException e)
                {
                    failed += packet.size();
                }
                catch (InterruptedException e)
                {
                    requests.forEach(request -> request.cancel(true));
                    Thread.currentThread().interrupt();
                    return new Pass(Set.copyOf(completed), groups.size() - completed.size(), input, output);
                }
            }
        }
        return new Pass(Set.copyOf(completed), failed, input, output);
    }

    static String scope(UUID runId, String account)
    {
        return account == null ? null : UUID.nameUUIDFromBytes((runId + ":account:" + account)
                        .getBytes(StandardCharsets.UTF_8)).toString();
    }

    static String id(Source source)
    {
        return source.fileId() + ":" + source.line();
    }
}
