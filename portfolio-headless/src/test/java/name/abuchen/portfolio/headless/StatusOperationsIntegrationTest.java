package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import name.abuchen.portfolio.money.Values;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
                properties = { "management.server.port=0", "management.prometheus.metrics.export.enabled=true",
                                "portfolio.status.inventory-initial-delay-ms=3600000",
                                "portfolio.access.pocket-id-initial-delay-ms=3600000",
                                "portfolio.classification.enabled=false", "portfolio.market-data.refresh-enabled=false" })
@Import(OidcTestConfiguration.class)
@SuppressWarnings("nls")
class StatusOperationsIntegrationTest extends PostgresIntegrationTest
{
    @TempDir static Path config;
    @LocalServerPort private int appPort;
    @LocalManagementPort private int managementPort;
    @Autowired private DSLContext database;
    @Autowired private StatusInventory inventory;
    @Autowired private CleanupScheduler cleanup;
    @Autowired private UserAccountRepository users;
    @Autowired private WorkspaceService workspaces;
    @Autowired private DatabasePortfolioRepository portfolios;
    @Autowired private QuoteMonitoring quotes;
    @Autowired private TransactionTemplate transaction;

    @DynamicPropertySource
    static void configureDirectory(DynamicPropertyRegistry registry)
    {
        registry.add("portfolio.data-directory", () -> config.toString());
    }

    @Test
    void countsWorkspaceDataAndServesOnlyAggregateMetricsOnTheManagementPort() throws Exception
    {
        var owner = user("Owner name", "inventory-owner@example.test");
        var pending = user("Pending account", "inventory-pending@example.test");
        var empty = user("Empty account", null);
        var first = workspaces.createDatabase(owner.id(), "First workspace", "EUR");
        var second = workspaces.createDatabase(owner.id(), "Second workspace", "EUR");
        var other = workspaces.createDatabase(pending.id(), "Other workspace", "EUR");
        users.markMissingInPocketId(pending.oidcIssuer(), pending.oidcSubject(), Instant.now());
        var client = BookingModelTest.client();
        BookingModel.apply(client, BookingModelTest.draft(client, "BUY", "100"), null);
        BookingModel.apply(client, BookingModelTest.draft(client, "ACCOUNT_TRANSFER", "25"), null);
        portfolios.importClient(first.id(), client);
        assertThat(database.fetchCount(TRANSACTION_LEGS, TRANSACTION_LEGS.WORKSPACE_ID.eq(first.id()))).isEqualTo(4);

        var waiting = inventory.status();
        assertThat(waiting.state()).isEqualTo(StatusInventory.State.WAITING);
        assertThat(waiting.totals()).isNull();
        assertThat(user(waiting, owner).counts()).isNull();

        inventory.refresh();
        var measured = inventory.status();
        assertThat(measured.state()).isEqualTo(StatusInventory.State.CURRENT);
        assertThat(measured.snapshotAt()).isNotNull();
        assertThat(measured.totals().users()).isEqualTo(3);
        assertThat(measured.totals().workspaces()).isEqualTo(3);
        assertThat(measured.totals().portfolios()).isEqualTo(2);
        assertThat(measured.totals().securities()).isEqualTo(1);
        assertThat(measured.totals().transactions()).isEqualTo(2);
        assertThat(measured.totals().pendingDeletions()).isEqualTo(1);
        assertThat(measured.totals().databaseBytes()).isPositive();
        var ownerStatus = user(measured, owner);
        assertThat(ownerStatus.workspaces()).extracting(StatusInventory.Workspace::id).containsExactly(first.id(), second.id());
        var firstCounts = ownerStatus.workspaces().getFirst().counts();
        var secondCounts = ownerStatus.workspaces().getLast().counts();
        assertThat(firstCounts.transactions()).isEqualTo(2);
        assertThat(firstCounts.estimatedBytes()).isGreaterThan(secondCounts.estimatedBytes());
        assertThat(ownerStatus.counts()).isEqualTo(firstCounts.plus(secondCounts));
        assertThat(user(measured, pending).missingSince()).isNotNull();
        assertThat(user(measured, pending).workspaces()).extracting(StatusInventory.Workspace::id).containsExactly(other.id());
        assertThat(user(measured, empty).workspaces()).isEmpty();

        database.execute("ALTER TABLE security_prices RENAME TO status_test_prices");
        try
        {
            inventory.refresh();
            var stale = inventory.status();
            assertThat(stale.state()).isEqualTo(StatusInventory.State.STALE);
            assertThat(stale.snapshotAt()).isEqualTo(measured.snapshotAt());
            assertThat(stale.totals()).isEqualTo(measured.totals());
        }
        finally
        {
            database.execute("ALTER TABLE status_test_prices RENAME TO security_prices");
        }

        var newWorkspace = workspaces.createDatabase(owner.id(), "New workspace", "EUR");
        assertThat(user(inventory.status(), owner).workspaces()).filteredOn(workspace -> workspace.id().equals(newWorkspace.id()))
                        .singleElement().satisfies(workspace -> assertThat(workspace.counts()).isNull());
        inventory.refresh();
        assertThat(inventory.status().state()).isEqualTo(StatusInventory.State.CURRENT);
        assertThat(inventory.status().totals().workspaces()).isEqualTo(4);

        var security = client.getSecurities().getFirst();
        var id = security.getUUID();
        var date = LocalDate.of(2026, 11, 16);
        var latest = new DatabasePortfolioRepository.LatestPriceUpdate(id, date, Values.Quote.factorize(123), null, null, null);
        var historical = List.of(
                        new DatabasePortfolioRepository.HistoricalPriceUpdate(id, date, Values.Quote.factorize(122)),
                        new DatabasePortfolioRepository.HistoricalPriceUpdate(id, date.minusDays(1), Values.Quote.factorize(121)));
        long revision = database.select(WORKSPACES.DATA_VERSION).from(WORKSPACES).where(WORKSPACES.ID.eq(first.id()))
                        .fetchSingle(WORKSPACES.DATA_VERSION);
        assertThat(portfolios.upsertMarketData(first.id(), revision, List.of(latest), Set.of(id), Instant.now(),
                        historical, "TEST")).isTrue();
        assertThat(portfolios.upsertMarketData(first.id(), revision + 1, List.of(latest), Set.of(id), Instant.now(),
                        historical, "TEST")).isFalse();
        transaction.executeWithoutResult(status -> {
            assertThat(portfolios.upsertHistoricalPrices(first.id(), revision + 1,
                            List.of(new DatabasePortfolioRepository.HistoricalPriceUpdate(id, date, 1)), "TEST")).isTrue();
            status.setRollbackOnly();
        });
        security.setTickerSymbol("PRIVATE_TEST_TICKER");
        quotes.attempted(first.id(), security, QuoteMonitoring.Kind.HISTORICAL, QuoteMonitoring.Source.SCHEDULED,
                        QuoteMonitoring.Problem.PROVIDER_ERROR);

        cleanup.csvSessions();
        assertThat(appPort).isNotEqualTo(managementPort);
        assertThat(get(appPort, "/actuator/prometheus").statusCode()).isIn(401, 403, 404);
        assertThat(get(appPort, "/api/workspaces/" + first.id()).statusCode()).isEqualTo(401);
        assertThat(get(managementPort, "/actuator/env").statusCode()).isIn(401, 403, 404);
        assertThat(get(managementPort, "/api/admin/status").statusCode()).isIn(401, 403, 404);
        assertThat(get(managementPort, "/oauth2/authorization/pocket-id").statusCode()).isIn(401, 403, 404);
        var metrics = get(managementPort, "/actuator/prometheus");
        assertThat(metrics.statusCode()).isEqualTo(200);
        assertThat(metrics.headers().firstValue("Content-Type")).hasValueSatisfying(type -> assertThat(type).contains("text/plain"));
        assertThat(metrics.body()).contains("portfolio_inventory_users 3", "portfolio_inventory_workspaces 4",
                        "portfolio_inventory_transactions 2", "portfolio_inventory_last_success_timestamp_seconds",
                        "portfolio_database_size_bytes", "portfolio_cleanup_runs_total", "portfolio_cleanup_duration_seconds",
                        "portfolio_cleanup_last_success_timestamp_seconds", "http_server_requests_seconds_count",
                        "jvm_memory_used_bytes", "hikaricp_connections",
                        "portfolio_quotes_stored_total{kind=\"latest\"} 1",
                        "portfolio_quotes_stored_total{kind=\"historical\"} 2",
                        "portfolio_quotes_affected_securities 1",
                        "portfolio_quotes_last_stored_timestamp_seconds{kind=\"historical\"}")
                        .doesNotContain(owner.email(), owner.displayName(), first.name(), first.id().toString(),
                                        owner.id().toString(), security.getTickerSymbol(), security.getName());
    }

    private UserAccount user(String name, String email)
    {
        return users.provision(OidcTestConfiguration.ISSUER, UUID.randomUUID().toString(), email, name);
    }

    private static StatusInventory.User user(StatusInventory.Status status, UserAccount account)
    {
        return status.users().stream().filter(user -> user.id().equals(account.id())).findFirst().orElseThrow();
    }

    private static HttpResponse<String> get(int port, String path) throws Exception
    {
        try (var http = HttpClient.newHttpClient())
        {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                            .timeout(Duration.ofSeconds(5)).build();
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }
}
