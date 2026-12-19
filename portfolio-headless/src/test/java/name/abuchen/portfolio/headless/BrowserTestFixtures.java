package name.abuchen.portfolio.headless;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

/** Synthetic fixtures built with PP's model and serializer, not hand-authored financial XML. */
final class BrowserTestFixtures
{
    static Client client(int securityCount, int tradeCount)
    {
        var client = new Client();
        client.setBaseCurrency("EUR");
        var account = new Account("Test Cash");
        account.setCurrencyCode("EUR");
        client.addAccount(account);
        var reserve = new Account("Test Reserve");
        reserve.setCurrencyCode("EUR");
        client.addAccount(reserve);
        var portfolio = new Portfolio("Test Broker");
        portfolio.setReferenceAccount(account);
        client.addPortfolio(portfolio);
        var secondPortfolio = new Portfolio("Test Second Broker");
        secondPortfolio.setReferenceAccount(reserve);
        client.addPortfolio(secondPortfolio);
        var deposit = new AccountTransaction(LocalDate.of(2022, 1, 1).atStartOfDay(), "EUR", 100_000_000L,
                        null, AccountTransaction.Type.DEPOSIT);
        account.addTransaction(deposit);
        for (int index = 0; index < securityCount; index++)
        {
            var security = new Security("Synthetic Fund " + (index + 1), "EUR");
            for (LocalDate date = LocalDate.of(2022, 1, 1); !date.isAfter(LocalDate.of(2025, 12, 31)); date = date.plusDays(1))
                security.addPrice(new SecurityPrice(date, BrowserTestApplication.quote(date).getValue()));
            client.addSecurity(security);
        }
        for (int index = 0; index < tradeCount; index++)
        {
            var trade = new BuySellEntry(index >= securityCount && index % 7 == 6 ? PortfolioTransaction.Type.SELL : PortfolioTransaction.Type.BUY);
            trade.setDate(LocalDate.of(2022, 1, 2).plusDays(index % 1000).atTime(12, index % 60));
            trade.setSecurity(client.getSecurities().get(index % securityCount));
            trade.setCurrencyCode("EUR");
            trade.setShares(Values.Share.factorize(1));
            trade.setAmount(10_100);
            trade.getPortfolioTransaction().addUnit(new Transaction.Unit(Transaction.Unit.Type.FEE, Money.of("EUR", 100)));
            trade.setAccount(account);
            trade.setPortfolio(portfolio);
            trade.insert();
        }
        if (securityCount > 0)
        {
            var dividend = new AccountTransaction(LocalDate.of(2024, 6, 15).atTime(12, 0), "EUR", 850,
                            client.getSecurities().getFirst(), AccountTransaction.Type.DIVIDENDS);
            dividend.addUnit(new Transaction.Unit(Transaction.Unit.Type.TAX, Money.of("EUR", 150)));
            account.addTransaction(dividend);
            account.addTransaction(new AccountTransaction(LocalDate.of(2024, 7, 1).atTime(12, 0), "EUR", 250,
                            null, AccountTransaction.Type.INTEREST));
        }
        var taxonomy = new Taxonomy("Synthetic allocation");
        var root = new Classification(null, "synthetic-root", "Allocation");
        taxonomy.setRootNode(root);
        var funds = new Classification(root, "synthetic-funds", "Funds");
        funds.setWeight(Classification.ONE_HUNDRED_PERCENT);
        root.addChild(funds);
        for (var security : client.getSecurities()) funds.addAssignment(new Classification.Assignment(security));
        client.addTaxonomy(taxonomy);
        return client;
    }

    static void write(Path directory) throws Exception
    {
        PortfolioFileImportService.configureHeadlessPlatform();
        for (var entry : List.of(new Object[] { "representative.xml", 3, 20 }, new Object[] { "large.xml", 25, 2000 }))
            ClientFactory.save(client((int) entry[1], (int) entry[2]), directory.resolve((String) entry[0]).toFile());
        ClientFactory.save(client(0, 0), directory.resolve("accounts.xml").toFile());
        Files.writeString(directory.resolve("deposit.csv"),
                        "Date;Type;Value;Currency;Note\n2024-08-12;DEPOSIT;123.45;EUR;Synthetic E2E deposit\n",
                        StandardCharsets.UTF_8);
        // Existing sanitized PP extractor fixture, rendered to a real text PDF.
        try (var input = BrowserTestFixtures.class.getResourceAsStream("/pdf/comdirect-buy.txt");
                        var document = new PDDocument())
        {
            if (input == null) throw new IllegalStateException("Missing sanitized PDF fixture");
            var lines = new String(input.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int offset = 0; offset < lines.size(); offset += 65)
            {
                var page = new PDPage();
                document.addPage(page);
                try (var content = new PDPageContentStream(document, page))
                {
                    content.beginText();
                    content.setFont(font, 8);
                    content.newLineAtOffset(20, 770);
                    content.setLeading(10);
                    for (String line : lines.subList(offset, Math.min(offset + 65, lines.size())))
                    {
                        var safe = new StringBuilder();
                        for (char letter : line.toCharArray())
                        {
                            try { font.encode(String.valueOf(letter)); safe.append(letter); }
                            catch (IllegalArgumentException e) { safe.append(' '); }
                        }
                        content.showText(safe.toString());
                        content.newLine();
                    }
                    content.endText();
                }
            }
            document.save(directory.resolve("statement.pdf").toFile());
        }
    }
}
