package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.ReconciliationModel.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import com.fasterxml.jackson.databind.ObjectMapper;

@SuppressWarnings("nls")
class ReconciliationReviewTest
{
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @Test
    void groupsSplitChargesAndNearSimultaneousReversalsWithoutMatchingOnAmountAlone() throws Exception
    {
        String csv = """
                        datetime;date;type;amount;tax;fee;currency;transaction id;description;counterparty
                        2026-03-16T18:42:02.984050Z;2026-03-16;Tax adjustment;0.03;;;EUR;BANK-REF-001;Tax Refund;Ada Example
                        2026-03-16T18:42:02.984003Z;2026-03-16;Tax adjustment;0;-0.03;;EUR;BANK-REF-002;Tax Optimisation;Ada Example
                        2026-03-16T16:00:04Z;2026-03-16;Tax adjustment;0.03;;;EUR;BANK-REF-003;Tax Refund;Ada Example
                        2026-04-04T10:00:00Z;2026-04-04;DIVIDEND;8.00;-2;;EUR;BANK-REF-051;Dividend;Ada Example
                        2026-04-04T10:00:00Z;2026-04-04;TAXES;0;-2;;EUR;BANK-REF-051;Tax component;Ada Example
                        2026-04-05T12:00:00Z;2026-04-05;TAXES;0;-2;;EUR;BANK-REF-052;Withholding tax;Ada Example
                        2026-05-04T10:00:00Z;2026-05-04;BUY;-10;;-1;EUR;BANK-REF-081;Buy;Ada Example
                        2026-05-04T10:00:00Z;2026-05-04;FEES;0;;-1;EUR;BANK-REF-081;Fee component;Ada Example
                        """;
        var file = new ReconciliationDocument(new MockMultipartFile("files", "statement.csv", "text/csv", csv.getBytes()));
        var entries = List.of(item(file, 2, "TAX_REFUND", "0.03", "0", "0"), item(file, 3, "TAXES", "0.03", "0", "0"),
                        item(file, 4, "TAX_REFUND", "0.03", "0", "0"), item(file, 5, "DIVIDEND", "8", "2", "0"),
                        item(file, 6, "TAXES", "2", "0", "0"), item(file, 7, "TAXES", "2", "0", "0"),
                        item(file, 8, "BUY", "10", "0", "1"), item(file, 9, "FEES", "1", "0", "0"));
        var seedChanges = entries.stream().map(entry -> new Change("example", "Sample", null,
                        new BookingModel.Draft(entry.item().transactionType(), entry.item().dateTime(), "cash", null,
                                        null, null, null, "EUR", entry.item().amount().amount().toPlainString(), null,
                                        null, null, null, null, null, null, null, null, null, null),
                        entry.source(), file.getOriginalFilename(), false)).toList();
        var groups = ReconciliationReview.groups(UUID.randomUUID(), Map.of(file.id(), file),
                        List.of(), entries, Set.of(), seedChanges, Map.of());

        var conflicts = groups.stream().filter(group -> group.wire().conflicting()).toList();
        assertThat(conflicts).hasSize(3);
        assertThat(conflicts).anySatisfy(group -> {
            assertThat(group.wire().rows().stream().map(row -> row.source().line()).toList()).containsExactly(3, 2);
            assertThat(group.omissions()).hasSize(2).noneMatch(ReconciliationReview.Omission::automatic);
        });
        assertThat(conflicts.stream().flatMap(group -> group.omissions().stream())
                        .filter(ReconciliationReview.Omission::automatic).map(omission -> omission.source().line()).toList())
                        .containsExactlyInAnyOrder(6, 9);
        assertThat(groups.stream().filter(group -> !group.wire().conflicting()).map(group -> group.wire().rows().getFirst().source().line()))
                        .containsExactlyInAnyOrder(4, 7);
        var serialized = json.writeValueAsString(groups.stream().map(ReconciliationReview.Group::wire).toList());
        assertThat(serialized).contains("Tax Optimisation", "2026-03-16T18:42:02.984003Z")
                        .doesNotContain("Ada", "Example", "BANK-REF-001");
        var refund = conflicts.getFirst().wire().rows().getLast();
        assertThat(refund.cells()).hasSize(refund.columns().size()).contains("");
    }

    private static ReconciliationImports.CsvReviewItem item(ReconciliationDocument file, int row, String type,
                    String amount, String tax, String fee)
    {
        return new ReconciliationImports.CsvReviewItem(new Source(file.id(), row),
                        new ApiDtos.CsvImportItem(row, "VALID", type, LocalDateTime.of(2026, 3, 16, 0, 0),
                                        null, null, null, null, money(amount), money(fee), money(tax), "cash", "Example",
                                        null, null, List.of()));
    }

    private static ApiDtos.MoneyValue money(String text)
    {
        return new ApiDtos.MoneyValue(new BigDecimal(text), "EUR");
    }

    @Test
    void onlyEscalatesOpenGroupsAndKeepsLocalResultsWhenAPacketFails() throws Exception
    {
        var fixture = fixture();
        var ai = mock(ReconciliationAi.class);
        when(ai.review(anyList(), anyList(), eq(false))).thenAnswer(call -> {
            List<ReviewGroup> packet = call.getArgument(0);
            if (packet.stream().noneMatch(group -> group.id().equals("ambiguity")))
                throw new IOException("test");
            return new ReconciliationAi.ReviewResponse(json.readTree("""
                            [{"groupId":"ambiguity","fileId":"synthetic","line":2,"interpretation":"UNRESOLVED"},
                             {"groupId":"ambiguity","fileId":"foreign-file","line":2,"interpretation":"COMPONENT"}]
                            """), 300, 30);
        });
        doReturn(new ReconciliationAi.ReviewResponse(json.createArrayNode(), 200, 20))
                        .when(ai).review(anyList(), anyList(), eq(true));

        var result = ReconciliationReview.evaluate(ai, fixture, List.of(), true, false);
        assertThat(result.failed()).isPositive();
        assertThat(result.escalated()).isEqualTo(2);
        assertThat(result.input()).isEqualTo(500);
        assertThat(result.output()).isEqualTo(50);
        assertThat(result.findings()).anySatisfy(finding -> {
            assertThat(finding.group().wire().id()).isEqualTo("ambiguity");
            assertThat(finding.interpretation()).isEqualTo("UNRESOLVED");
        });
        verify(ai).review(argThat(groups -> groups.size() == 2 && groups.stream().allMatch(ReviewGroup::conflicting)),
                        anyList(), eq(true));
    }

    @Test
    void benchmarksConfiguredModelsAgainstSyntheticBookingGroups() throws Exception
    {
        Assumptions.assumeTrue(Boolean.getBoolean("portfolio.ai-review.benchmark"));
        var base = System.getenv("PORTFOLIO_AI_BASE_URL");
        var key = System.getenv("PORTFOLIO_AI_API_KEY");
        var model = System.getenv("PORTFOLIO_AI_MODEL");
        var strong = System.getenv("PORTFOLIO_AI_REVIEW_MODEL");
        assertThat(java.util.stream.Stream.of(base, key, model, strong)
                        .allMatch(setting -> setting != null && !setting.isBlank()))
                        .as("benchmark provider configuration is complete").isTrue();
        var ai = new ReconciliationAi(json, true, base, key, model);
        ReflectionTestUtils.setField(ai, "strongerModel", strong);
        var fixture = fixture();
        for (String strategy : List.of("standard", "escalation", "strong"))
        {
            var result = ReconciliationReview.evaluate(ai, fixture, List.of(), strategy.equals("escalation"),
                            strategy.equals("strong"));
            var expected = Map.of("ambiguity", "UNRESOLVED", "component", "COMPONENT", "reversal", "REVERSAL");
            var matched = new java.util.HashSet<String>();
            int falseCorrections = 0;
            for (var finding : result.findings())
            {
                String truth = expected.get(finding.group().wire().id());
                if (finding.interpretation().equals(truth))
                    matched.add(finding.group().wire().id());
                else if (Set.of("COMPONENT", "REVERSAL").contains(finding.interpretation()))
                    falseCorrections++;
            }
            System.out.printf("BOOKING_REVIEW %s matched=%d/%d falseCorrections=%d unresolved=%d failures=%d input=%d output=%d millis=%d%n",
                            strategy, matched.size(), expected.size(), falseCorrections,
                            result.findings().stream().filter(finding -> finding.interpretation().equals("UNRESOLVED")).count(),
                            result.failed(), result.input(), result.output(), result.millis());
            assertThat(result.failed()).isZero();
        }
    }

    private static List<ReconciliationReview.Group> fixture()
    {
        var groups = new ArrayList<ReconciliationReview.Group>();
        groups.add(group("ambiguity", true, row(2, "0.03", "", "Tax Refund", "2026-03-16T18:42:02.984050Z", "VALID TAX_REFUND 0.03 EUR"),
                        row(3, "0", "-0.03", "Tax Optimisation", "2026-03-16T18:42:02.984003Z", "DUPLICATE TAXES 0.03 EUR")));
        groups.add(group("component", true, row(4, "0", "-2", "Tax component included in ref-51", "2026-04-03T10:00:00Z", "VALID TAXES 2 EUR"),
                        row(5, "8", "-2", "Net dividend after withholding tax ref-51", "2026-04-03T10:00:00Z", "VALID DIVIDEND 8 EUR")));
        groups.add(group("reversal", false, row(6, "-12", "", "Debit for ref-61", "2026-04-04T10:00:00Z", "VALID FEES 12 EUR"),
                        row(7, "12", "", "Cancellation of debit ref-61", "2026-04-04T10:00:01Z", "VALID FEES_REFUND 12 EUR")));
        for (int i = 8; i < 36; i++)
            groups.add(group("separate-" + i, false, row(i, "-2", "", "Separate account fee", "2026-05-01T10:00:00Z", "VALID FEES 2 EUR")));
        return List.copyOf(groups);
    }

    private static ReconciliationReview.Group group(String id, boolean conflicting, ReviewRow... rows)
    {
        return new ReconciliationReview.Group(new ReviewGroup(id, List.of(rows), conflicting), List.of());
    }

    private static ReviewRow row(int number, String cash, String tax, String note, String time, String booking)
    {
        return new ReviewRow(new Source("synthetic", number), "test-account", List.of("amount", "tax", "description", "datetime", "currency"),
                        List.of(cash, tax, note, time, "EUR"), List.of(booking));
    }
}
