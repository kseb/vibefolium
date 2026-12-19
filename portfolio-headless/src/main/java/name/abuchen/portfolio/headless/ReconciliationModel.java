package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

final class ReconciliationModel
{
    enum ActionType { CREATE, EDIT, DELETE, LINK_TRANSFER, CASH_ADJUSTMENT, POSITION_ADJUSTMENT, SPLIT, EXCHANGE }

    record Source(String fileId, int line) {}
    record Line(int number, String text) {}
    record PreviewLine(int number, String text, List<String> cells) {}
    record FileInfo(String id, String name, boolean pdf, boolean hasReadableText, List<PreviewLine> lines,
                    int csvHeaderLine, int lineCount) {}
    record FileDecision(String fileId, boolean exclude, String accountId, String portfolioId,
                    List<ApiDtos.CsvColumnMapping> columns, ApiDtos.CsvAmountSemantics amountSemantics) {}
    record Control(String ownerId, String securityId, LocalDate date, String expected, Source source) {}
    record CorporateAction(String portfolioId, String securityId, String targetSecurityId, String targetIsin,
                    String targetName, LocalDate date, String numerator, String denominator, String cost,
                    boolean quotesAlreadyAdjusted) {}
    record Action(ActionType type, Source source, String transactionId, String counterpartId, BookingModel.Draft draft,
                    Control control, CorporateAction corporate) {}
    record SpinOff(Source source, List<Integer> lines, String portfolioId, String portfolioName, String isin,
                    String securityName, LocalDate date, BigDecimal shares) {}
    record SpinOffApproval(Source source, String portfolioId) {}
    record Decisions(List<FileDecision> files, List<Control> controls, List<Action> actions, List<SpinOffApproval> approvedSpinOffs)
    {
        Decisions
        {
            approvedSpinOffs = approvedSpinOffs == null ? List.of() : List.copyOf(approvedSpinOffs);
        }

        Decisions(List<FileDecision> files, List<Control> controls, List<Action> actions)
        {
            this(files, controls, actions, List.of());
        }
    }
    record BookingMoney(String amount, String currency) {}
    record BookingAmounts(BookingMoney booked, BookingMoney gross, BookingMoney taxes, BookingMoney fees) {}
    record Change(String transactionId, String owner, BookingModel.Draft before, BookingModel.Draft after,
                    Source source, String fileName, boolean ai, BookingAmounts beforeAmounts, BookingAmounts afterAmounts,
                    String amountEditKey)
    {
        Change(String transactionId, String owner, BookingModel.Draft before, BookingModel.Draft after,
                        Source source, String fileName, boolean ai)
        {
            this(transactionId, owner, before, after, source, fileName, ai, null, null, null);
        }

        Change withAmountEditKey(String key)
        {
            return new Change(transactionId, owner, before, after, source, fileName, ai, beforeAmounts, afterAmounts, key);
        }
    }
    record AmountEditRequest(UUID token, String key, String booked, String taxes, String fees, boolean reset) {}
    record AmountEdit(String key, Source source) {}
    record Comparison(String owner, String security, String unit, LocalDate date, BigDecimal before,
                    BigDecimal after, BigDecimal expected, BigDecimal remaining, Source source) {}
    record RowResolution(List<Source> sources, String reason) {}
    record ReviewRow(Source source, String accountScope, List<String> columns, List<String> cells, List<String> bookings) {}
    record ReviewGroup(String id, List<ReviewRow> rows, boolean conflicting) {}
    record ReviewBalance(Source source, String accountScope, LocalDate date, String currency, BigDecimal projected, BigDecimal expected) {}
    record ReviewDisclosure(UUID token, String recipient, String model, String strongerModel,
                    List<ReviewGroup> groups, List<ReviewBalance> balances) {}
    record EvidenceBooking(Source source, String sourceText, String owner, BookingModel.Draft booking,
                    BookingMoney amount, boolean existing) {}
    record TransferCandidate(String id, EvidenceBooking withdrawal, EvidenceBooking deposit, List<String> reasons,
                    boolean selected, boolean automatic, boolean available) {}
    record TransferSelection(UUID token, String candidateId, boolean selected) {}
    record ReviewSelection(UUID token, String alternativeId, boolean selected) {}
    record ReviewAlternative(String id, Source omitted, boolean existing, boolean selected, List<Comparison> comparisons) {}
    record ReviewFinding(List<Source> sources, String interpretation, List<ReviewAlternative> alternatives,
                    boolean appliedAutomatically, List<EvidenceBooking> bookings) {}
    record ReviewResult(List<ReviewFinding> findings, int reviewedGroups, int escalatedGroups, int failedGroups,
                    long inputTokens, long outputTokens, long elapsedMillis) {}
    record Proposal(UUID token, long dataVersion, boolean canConfirm, List<Change> changes,
                    List<Comparison> comparisons, List<String> issues, List<Control> suggestedControls,
                    List<Action> suggestedActions, List<SpinOff> spinOffs, List<RowResolution> rowResolutions, boolean reviewAvailable, ReviewResult review, List<TransferCandidate> transfers) {}
    record FileStatus(String fileId, String accountId, String portfolioId, List<ApiDtos.CsvSourceColumn> columns,
                    List<String> issues, boolean ai, boolean aiReviewed, boolean holdings)
    {
        FileStatus(String fileId, String accountId, String portfolioId, List<ApiDtos.CsvSourceColumn> columns,
                        List<String> issues, boolean ai)
        {
            this(fileId, accountId, portfolioId, columns, issues, ai, false, false);
        }
    }
    record View(UUID id, Instant expiresAt, BookingService.Options options, List<FileInfo> files,
                    List<FileStatus> status, Decisions decisions, Proposal proposal, Result result, List<AmountEdit> amountEdits) {}
    record Provider(boolean enabled, String recipient) {}
    record Disclosure(UUID token, String recipient, List<Excerpt> excerpts, List<OwnerExcerpt> owners) {}
    record Excerpt(String fileId, int line, String text, String issue)
    {
        Excerpt(String fileId, int line, String text)
        {
            this(fileId, line, text, null);
        }
    }
    record OwnerExcerpt(String id, String kind, String label, String currency) {}
    record Consent(UUID token) {}
    record Confirmation(UUID token) {}
    record Result(UUID runId, long dataVersion, int changes) {}

    private ReconciliationModel() {}
}
