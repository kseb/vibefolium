package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;
import static name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;
import static name.abuchen.portfolio.headless.db.tables.TransactionUnits.TRANSACTION_UNITS;
import static name.abuchen.portfolio.headless.db.tables.Users.USERS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.ObjectMapper;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcTestConfiguration.class)
class TransactionDeletionIntegrationTest extends PostgresIntegrationTest
{
    @Autowired private MockMvc mvc;
    @Autowired private DSLContext database;
    @Autowired private ObjectMapper mapper;
    @Autowired private OidcUserProvisioningService provisioning;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private DatabasePortfolioRepository portfolios;
    @Autowired private DatabaseClientReconstructionService reconstruction;

    private UUID workspaceId;
    private OidcLoginRequestPostProcessor owner;

    @BeforeEach
    void setUp()
    {
        database.deleteFrom(WORKSPACES).execute();
        database.deleteFrom(USERS).execute();
        var principal = principal("deletion-owner"); //$NON-NLS-1$
        owner = oidcLogin().oidcUser(principal);
        workspaceId = workspaces.createDatabase(principal.localUser().id(), "Deletion", "EUR").id(); //$NON-NLS-1$ //$NON-NLS-2$
        portfolios.importClient(workspaceId, client());
    }

    @Test
    void deletesSeveralEconomicEventsIncludingAllCoupledLegsAndAdvancesRevision() throws Exception
    {
        var eventIds = database.select(ECONOMIC_EVENTS.ID).from(ECONOMIC_EVENTS)
                        .where(ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId)).fetch(ECONOMIC_EVENTS.ID);
        assertThat(eventIds).hasSize(2);
        long version = revision();

        mvc.perform(delete("/api/workspaces/{id}/transactions", workspaceId).with(owner).with(csrf()) //$NON-NLS-1$
                        .contentType("application/json") //$NON-NLS-1$
                        .content(mapper.writeValueAsBytes(Map.of("transactionIds", eventIds)))) //$NON-NLS-1$
                        .andExpect(status().isOk()).andExpect(jsonPath("$.deleted").value(2)) //$NON-NLS-1$
                        .andExpect(jsonPath("$.dataVersion").value(version + 1)); //$NON-NLS-1$

        assertThat(database.fetchCount(ECONOMIC_EVENTS, ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId))).isZero();
        assertThat(database.fetchCount(TRANSACTION_LEGS, TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId))).isZero();
        assertThat(database.fetchCount(TRANSACTION_UNITS)).isZero();
        assertThat(reconstruction.reconstructCurrent(workspaceId).client().getAllTransactions()).isEmpty();
    }

    @Test
    void unknownEventMakesTheWholeBatchFailWithoutDeletingAnything() throws Exception
    {
        UUID existing = database.select(ECONOMIC_EVENTS.ID).from(ECONOMIC_EVENTS)
                        .where(ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId)).fetchAny(ECONOMIC_EVENTS.ID);
        int before = database.fetchCount(ECONOMIC_EVENTS, ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId));
        long version = revision();

        mvc.perform(delete("/api/workspaces/{id}/transactions", workspaceId).with(owner).with(csrf()) //$NON-NLS-1$
                        .contentType("application/json").content(mapper.writeValueAsBytes( //$NON-NLS-1$
                                        Map.of("transactionIds", List.of(existing, UUID.randomUUID()))))) //$NON-NLS-1$
                        .andExpect(status().isNotFound());

        assertThat(database.fetchCount(ECONOMIC_EVENTS, ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId))).isEqualTo(before);
        assertThat(revision()).isEqualTo(version);
    }

    private Client client()
    {
        var client = new Client();
        client.setBaseCurrency("EUR"); //$NON-NLS-1$
        var account = new Account("Cash"); //$NON-NLS-1$
        account.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addAccount(account);
        var portfolio = new Portfolio("Brokerage"); //$NON-NLS-1$
        portfolio.setReferenceAccount(account);
        client.addPortfolio(portfolio);
        var security = new Security("Example ETF", "EUR"); //$NON-NLS-1$ //$NON-NLS-2$
        client.addSecurity(security);

        var buy = new BuySellEntry(portfolio, account);
        buy.setType(PortfolioTransaction.Type.BUY);
        buy.setDate(LocalDateTime.of(2024, 1, 10, 12, 0));
        buy.setSecurity(security);
        buy.setShares(Values.Share.factorize(2));
        buy.setMonetaryAmount(Money.of("EUR", Values.Amount.factorize(20))); //$NON-NLS-1$
        buy.insert();
        account.addTransaction(new AccountTransaction(LocalDateTime.of(2024, 1, 11, 12, 0), "EUR", //$NON-NLS-1$
                        Values.Amount.factorize(100), null, AccountTransaction.Type.DEPOSIT));
        return client;
    }

    private long revision()
    {
        return workspaces.findById(workspaceId).orElseThrow().dataVersion();
    }

    private PortfolioOidcPrincipal principal(String subject)
    {
        var now = Instant.now();
        var oidc = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_USER")), //$NON-NLS-1$
                        new OidcIdToken("id-token", now, now.plusSeconds(300), //$NON-NLS-1$
                                        Map.of("iss", OidcTestConfiguration.ISSUER, "sub", subject, "name", subject))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return new PortfolioOidcPrincipal(provisioning.provision(oidc), oidc);
    }
}
