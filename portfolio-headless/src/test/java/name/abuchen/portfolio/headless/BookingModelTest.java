package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.*;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import name.abuchen.portfolio.model.*;

class BookingModelTest
{
    static Client client()
    {
        var client = new Client();
        client.setBaseCurrency("EUR");
        for (String name : List.of("Cash", "Second cash"))
        {
            var a = new Account(name);
            a.setCurrencyCode("EUR");
            client.addAccount(a);
        }
        for (String name : List.of("Broker", "Second broker"))
        {
            var p = new Portfolio(name);
            p.setReferenceAccount(client.getAccounts().getFirst());
            client.addPortfolio(p);
        }
        client.addSecurity(new Security("Example fund", "EUR"));
        return client;
    }

    static BookingModel.Draft draft(Client client, String type, String amount)
    {
        return new BookingModel.Draft(type, LocalDateTime.of(2024, 1, 5, 12, 0),
                        client.getAccounts().getFirst().getUUID(), client.getPortfolios().getFirst().getUUID(),
                        List.of("BUY", "SELL", "DIVIDEND", "DELIVERY_INBOUND", "DELIVERY_OUTBOUND",
                                        "PORTFOLIO_TRANSFER").contains(type)
                                                        ? client.getSecurities().getFirst().getUUID()
                                                        : "",
                        client.getAccounts().get(1).getUUID(), client.getPortfolios().get(1).getUUID(), "EUR", amount,
                        amount,
                        List.of("BUY", "SELL", "DIVIDEND", "DELIVERY_INBOUND", "DELIVERY_OUTBOUND",
                                        "PORTFOLIO_TRANSFER").contains(type) ? "2" : "0",
                        "0", "0", "", "", "", "Note", null, null, null);
    }

    @ParameterizedTest
    @ValueSource(strings = { "BUY", "SELL", "DIVIDEND", "DEPOSIT", "WITHDRAWAL", "INTEREST", "INTEREST_CHARGE", "FEES",
                    "FEES_REFUND", "TAXES", "TAX_REFUND", "DELIVERY_INBOUND", "DELIVERY_OUTBOUND", "ACCOUNT_TRANSFER",
                    "PORTFOLIO_TRANSFER" })
    void supportsEveryBookingTypeAndPreservesPpIdentitiesWhenEditing(String type) throws Exception
    {
        var client = client();
        var applied = BookingModel.apply(client, draft(client, type, "100"), null);
        var ids = applied.legs().stream().map(p -> p.getTransaction().getUUID()).toList();
        var first = applied.legs().getFirst();
        first.getTransaction().setSource("Original import.pdf");
        var clone = ClientFactory.duplicate(client);
        var pair = BookingModel.allLegs(clone).stream()
                        .filter(p -> p.getTransaction().getUUID().equals(first.getTransaction().getUUID())).findFirst()
                        .orElseThrow();
        var edited = BookingModel.apply(clone, draft(clone, type, "110"), pair);
        assertThat(edited.legs().stream().map(p -> p.getTransaction().getUUID()).toList())
                        .containsExactlyElementsOf(ids);
        assertThat(edited.legs().getFirst().getTransaction().getSource()).isEqualTo("Original import.pdf");
        assertThat(edited.legs().getFirst().getTransaction().getAmount()).isEqualTo(11000);
        assertThat(first.getTransaction().getAmount()).isEqualTo(10000);
    }

    @Test
    void rejectsTypeChangesAndInvalidPrecision()
    {
        var client = client();
        var original = BookingModel.apply(client, draft(client, "BUY", "100"), null);
        assertThatThrownBy(() -> BookingModel.apply(client, draft(client, "SELL", "100"), original.legs().getFirst()))
                        .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BookingModel.apply(client, draft(client, "BUY", "100.001"), null))
                        .isInstanceOf(IllegalArgumentException.class);
    }

    static BookingModel.Draft forexDraft(Client client, String type)
    {
        var base = draft(client, type, "100");
        return new BookingModel.Draft(type, base.dateTime(), base.accountId(), base.portfolioId(), base.securityId(),
                        base.targetAccountId(), base.targetPortfolioId(), "EUR", "100", "110", base.shares(), "10", "0",
                        type.equals("ACCOUNT_TRANSFER") ? "" : "USD", "100", "0.9", "FX note", null, null, null);
    }

    @Test
    void foreignTradeAndAccountTransferRetainExactPpUnitsWhenEdited() throws Exception
    {
        var client = client();
        client.getSecurities().getFirst().setCurrencyCode("USD");
        var trade = BookingModel.apply(client, forexDraft(client, "BUY"), null);
        var unit = trade.legs().get(1).getTransaction().getUnit(Transaction.Unit.Type.GROSS_VALUE).orElseThrow();
        assertThat(unit.getAmount().getAmount()).isEqualTo(9000);
        assertThat(unit.getForex().getAmount()).isEqualTo(10000);
        client.getAccounts().get(1).setCurrencyCode("USD");
        var source = forexDraft(client, "ACCOUNT_TRANSFER");
        var transfer = new BookingModel.Draft(source.type(), source.dateTime(), source.accountId(),
                        source.portfolioId(), "", source.targetAccountId(), source.targetPortfolioId(), "EUR", "100",
                        "110", "0", "0", "0", "", "", "0.9090909091", source.note(), null, null, null);
        var applied = BookingModel.apply(client, transfer, null);
        var existing = applied.legs().getFirst();
        var originalUnits = existing.getTransaction().getUnits().toList();
        var edited = BookingModel.apply(client, BookingModel.draft(existing), existing);
        assertThat(edited.legs().getFirst().getTransaction().getUnits().toList()).usingRecursiveComparison()
                        .isEqualTo(originalUnits);
        assertThat(edited.legs().get(1).getTransaction().getCurrencyCode()).isEqualTo("USD");
    }
}
