package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.ReconciliationModel.*;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;

/**
 * Extends the CSV matcher with statement evidence across uploads. The PP
 * importers validate the individual bookings but do not match cash legs across
 * CSV and PDF documents. Linking uses PP's account transfer model.
 */
@SuppressWarnings("nls")
final class ReconciliationTransfers
{
    private static final Pattern PURPOSE = Pattern.compile(
                    "(?iu)\\b(?:buchungstext|verwendungszweck|payment purpose|purpose)\\s*:\\s*(.+?)(?=\\s+(?:ref\\b|referenz\\b|reference\\b)|$)");
    private static final Pattern TRANSFER_PURPOSE = Pattern.compile(
                    "\\b(?:ubertrag|umbuchung|internal transfer|account transfer|transfer (?:to|from) (?:checking|savings|(?:my |own )?account))\\b");

    private ReconciliationTransfers()
    {
    }

    static List<TransferCandidate> apply(Client client, Set<String> existing, Map<String, Source> sources,
                    Map<String, ReconciliationDocument> files, List<FileStatus> status, Map<String, Boolean> selections)
    {
        var legs = ReconciliationChanges.legs(client);
        var entries = new LinkedHashMap<CsvTransferMatcher.Entry, String>();
        for (var entry : CsvTransferMatcher.persisted(client))
        {
            String id = entry.transaction().getUUID();
            if (existing.contains(id))
                entries.put(entry, "existing:" + id);
            else
            {
                var source = sources.get(id);
                if (source != null)
                {
                    String key = String.join(":", source.fileId(), Integer.toString(source.line()),
                                    entry.account().getUUID(), entry.direction().name());
                    if (source.line() == 0)
                    {
                        var tx = entry.transaction();
                        key += ":" + tx.getDateTime() + ":" + tx.getMonetaryAmount() + ":" + tx.getNote();
                    }
                    entries.put(entry, key);
                }
            }
        }
        var counts = new HashMap<String, Integer>();
        entries.values().forEach(key -> counts.merge(key, 1, Integer::sum));
        var transactionIds = new HashMap<String, String>();
        var candidates = new ArrayList<CsvTransferMatcher.Entry>();
        entries.forEach((entry, key) -> {
            if (counts.get(key) == 1)
            {
                transactionIds.put(key, entry.transaction().getUUID());
                var source = sources.get(entry.transaction().getUUID());
                boolean persisted = existing.contains(entry.transaction().getUUID());
                candidates.add(new CsvTransferMatcher.Entry(key, null, null, source == null ? 0 : source.line(),
                                entry.account(), entry.transaction(), entry.direction(), persisted));
            }
        });

        var accountIbans = new HashMap<String, Set<String>>();
        for (var account : client.getAccounts())
            accountIbans.put(account.getUUID(), CsvTargetMatcher.accountIbans(account));
        for (var file : status)
        {
            var document = files.get(file.fileId());
            if (file.accountId() == null || document == null || !accountIbans.containsKey(file.accountId()))
                continue;
            var ibans = CsvTargetMatcher.statementIbans(document.csv());
            if (ibans.size() == 1)
                accountIbans.get(file.accountId()).addAll(ibans);
        }
        var distinctIbans = new HashMap<String, Integer>();
        accountIbans.values().forEach(ids -> ids.forEach(iban -> distinctIbans.merge(iban, 1, Integer::sum)));

        var destinationPatterns = new HashMap<String, List<Pattern>>();
        accountIbans.forEach((account, ids) -> destinationPatterns.put(account, ids.stream()
                        .filter(iban -> distinctIbans.get(iban) == 1).map(ReconciliationTransfers::ibanPattern).toList()));

        var evidence = new HashMap<String, TransferEvidence>();
        for (var candidate : candidates)
        {
            var source = sources.get(candidate.transaction().getUUID());
            String raw = sourceText(source, files);
            evidence.put(candidate.id(), TransferEvidence.from(candidate.transaction().getNote(), raw));
        }
        var matches = CsvTransferMatcher.match(candidates, CsvTransferMatcher.DEFAULT_DATE_TOLERANCE_DAYS, (out, in) -> {
            var withdrawal = evidence.get(out.id());
            var deposit = evidence.get(in.id());
            if (destinationPatterns.get(in.account().getUUID()).stream()
                            .anyMatch(pattern -> pattern.matcher(withdrawal.text()).find()))
                return "Destination account IBAN matches";
            if (withdrawal.references().stream().anyMatch(deposit.references()::contains))
                return "Shared booking reference";
            if (!withdrawal.purpose().isEmpty() && withdrawal.purpose().equals(deposit.purpose()))
                return "Matching transfer purpose";
            return null;
        });

        var selected = new HashSet<String>();
        var automatic = new HashSet<String>();
        var used = new HashSet<String>();
        for (var match : matches)
            if (Boolean.TRUE.equals(selections.get(match.id())))
                select(match, selected, used);
        for (var match : matches)
            if (!selections.containsKey(match.id()) && !match.ambiguous()
                            && ("HIGH".equals(match.confidenceLevel()) || match.reasons().contains("matching reference text"))
                            && select(match, selected, used))
                automatic.add(match.id());

        var result = new ArrayList<TransferCandidate>();
        for (var match : matches)
        {
            String out = transactionIds.get(match.withdrawal().id());
            String in = transactionIds.get(match.deposit().id());
            boolean chosen = selected.contains(match.id());
            boolean available = chosen || !used.contains(match.withdrawal().id()) && !used.contains(match.deposit().id());
            var reasons = match.reasons().stream().filter(reason -> !match.ambiguous()
                            || !reason.equals("matching reference text"))
                            .map(reason -> reason.startsWith("date difference: ") ? "Booking dates within three days" : reason)
                            .toList();
            result.add(new TransferCandidate(match.id(), booking(legs.get(out), sources.get(out), files, existing.contains(out)),
                            booking(legs.get(in), sources.get(in), files, existing.contains(in)), reasons, chosen,
                            automatic.contains(match.id()), available));
        }
        for (var match : matches)
            if (selected.contains(match.id()))
                ReconciliationChanges.link(legs, transactionIds.get(match.withdrawal().id()), transactionIds.get(match.deposit().id()));
        return List.copyOf(result);
    }

    private static boolean select(CsvTransferMatcher.Match match, Set<String> selected, Set<String> used)
    {
        if (used.contains(match.withdrawal().id()) || used.contains(match.deposit().id()))
            return false;
        selected.add(match.id());
        used.add(match.withdrawal().id());
        used.add(match.deposit().id());
        return true;
    }

    static EvidenceBooking booking(ReconciliationChanges.Leg leg, Source source, Map<String, ReconciliationDocument> files,
                    boolean existing)
    {
        String text = sourceText(source, files);
        if (leg == null)
            return new EvidenceBooking(source, text, null, null, null, false);
        var owner = leg.pair().getOwner();
        String name = owner instanceof Account account ? account.getName()
                        : ((name.abuchen.portfolio.model.Portfolio) owner).getName();
        var tx = leg.pair().getTransaction();
        long signed = tx instanceof AccountTransaction cash && cash.getType().isDebit() ? -tx.getAmount() : tx.getAmount();
        var amount = tx.getCurrencyCode() == null ? null : new BookingMoney(BookingModel.amount(signed), tx.getCurrencyCode());
        return new EvidenceBooking(source, text, name, leg.draft(), amount, existing);
    }

    private static String sourceText(Source source, Map<String, ReconciliationDocument> files)
    {
        var file = source == null ? null : files.get(source.fileId());
        var line = file == null ? null : file.line(source.line());
        return line == null ? null : line.text();
    }

    private static Pattern ibanPattern(String iban)
    {
        return Pattern.compile("(?i)\\b" + String.join("\\h*", iban.split("")) + "\\b");
    }

    private record TransferEvidence(String text, Set<String> references, String purpose)
    {
        static TransferEvidence from(String note, String raw)
        {
            var description = note == null ? "" : note;
            var text = description + " | " + (raw == null ? "" : raw);
            var references = Set.copyOf(ReconciliationEvidence.bankIds(text));
            var field = PURPOSE.matcher(description);
            var purpose = field.find() ? field.group(1) : description;
            purpose = Normalizer.normalize(purpose.toLowerCase(Locale.ROOT), Normalizer.Form.NFKD)
                            .replaceAll("\\p{M}+", "").replaceAll("\\bueber", "uber")
                            .replaceAll("[^a-z0-9]+", " ").strip();
            if (!TRANSFER_PURPOSE.matcher(purpose).find() || !purpose.contains(" "))
                purpose = "";
            return new TransferEvidence(text, references, purpose);
        }
    }
}
