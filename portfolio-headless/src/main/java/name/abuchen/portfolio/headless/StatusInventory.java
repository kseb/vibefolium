package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.UserAccountRepository.POCKET_ID_MISSING_SINCE;
import static name.abuchen.portfolio.headless.db.tables.Users.USERS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.ToLongFunction;

import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.autoconfigure.web.server.ManagementPortType;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

@Component
@SuppressWarnings("nls")
class StatusInventory
{
    private static final Logger LOG = LoggerFactory.getLogger(StatusInventory.class);
    private static final Duration MAX_AGE = Duration.ofMinutes(10);

    // Each branch counts only its own rows. Ownership joins route child rows without a workspace ID.
    private static final String WORKSPACE_COUNTS = """
                    WITH storage(workspace_id, bytes, portfolios, securities, transactions) AS (
                        SELECT id, pg_column_size(w)::bigint, 0::bigint, 0::bigint, 0::bigint FROM workspaces w
                        UNION ALL
                        SELECT workspace_id, sum(pg_column_size(a)), 0, 0, 0 FROM accounts a GROUP BY workspace_id
                        UNION ALL
                        SELECT workspace_id, sum(pg_column_size(p)), count(*), 0, 0
                          FROM investment_portfolios p GROUP BY workspace_id
                        UNION ALL
                        SELECT workspace_id, sum(pg_column_size(s)), 0, count(*), 0
                          FROM securities s GROUP BY workspace_id
                        UNION ALL
                        SELECT s.workspace_id, sum(pg_column_size(p)), 0, 0, 0
                          FROM security_prices p JOIN securities s ON s.id = p.security_id GROUP BY s.workspace_id
                        UNION ALL
                        SELECT s.workspace_id, sum(pg_column_size(p)), 0, 0, 0
                          FROM security_properties p JOIN securities s ON s.id = p.security_id GROUP BY s.workspace_id
                        UNION ALL
                        SELECT workspace_id, sum(pg_column_size(e)), 0, 0, count(*)
                          FROM economic_events e GROUP BY workspace_id
                        UNION ALL
                        SELECT workspace_id, sum(pg_column_size(l)), 0, 0, 0
                          FROM transaction_legs l GROUP BY workspace_id
                        UNION ALL
                        SELECT l.workspace_id, sum(pg_column_size(u)), 0, 0, 0
                          FROM transaction_units u JOIN transaction_legs l ON l.id = u.transaction_leg_id
                          GROUP BY l.workspace_id
                        UNION ALL
                        SELECT workspace_id, sum(pg_column_size(t)), 0, 0, 0 FROM taxonomies t GROUP BY workspace_id
                        UNION ALL
                        SELECT workspace_id, sum(pg_column_size(c)), 0, 0, 0 FROM classifications c GROUP BY workspace_id
                        UNION ALL
                        SELECT workspace_id, sum(pg_column_size(a)), 0, 0, 0
                          FROM classification_assignments a GROUP BY workspace_id
                        UNION ALL
                        SELECT workspace_id, sum(pg_column_size(s)), 0, 0, 0
                          FROM security_classification_states s GROUP BY workspace_id
                        UNION ALL
                        SELECT workspace_id, sum(pg_column_size(a)), 0, 0, 0
                          FROM security_merge_audit a GROUP BY workspace_id
                        UNION ALL
                        SELECT workspace_id, sum(pg_column_size(a)), 0, 0, 0
                          FROM transaction_shares_audit a GROUP BY workspace_id
                        UNION ALL
                        SELECT workspace_id, sum(pg_column_size(a)), 0, 0, 0 FROM booking_audit a GROUP BY workspace_id
                        UNION ALL
                        SELECT workspace_id, sum(pg_column_size(a)), 0, 0, 0
                          FROM reconciliation_audit a GROUP BY workspace_id
                    )
                    SELECT workspace_id, sum(bytes)::bigint AS estimated_bytes, sum(portfolios)::bigint AS portfolios,
                           sum(securities)::bigint AS securities, sum(transactions)::bigint AS transactions
                      FROM storage
                     GROUP BY workspace_id
                    """;

    enum State
    {
        WAITING, CURRENT, STALE, FAILED
    }

    record Counts(long portfolios, long securities, long transactions, long estimatedBytes)
    {
        private static final Counts ZERO = new Counts(0, 0, 0, 0);

        Counts plus(Counts other)
        {
            return new Counts(portfolios + other.portfolios, securities + other.securities,
                            transactions + other.transactions, estimatedBytes + other.estimatedBytes);
        }
    }

    record Totals(long users, long workspaces, long portfolios, long securities, long transactions, long databaseBytes,
                    long pendingDeletions)
    {
    }

    record Workspace(UUID id, String name, Counts counts)
    {
    }

    record User(UUID id, String displayName, String email, Instant lastLoginAt, Instant missingSince,
                    Counts counts, List<Workspace> workspaces)
    {
    }

    record Status(Instant snapshotAt, State state, Totals totals, List<User> users)
    {
    }

    private record Snapshot(Instant takenAt, Totals totals, Map<UUID, Counts> workspaces)
    {
    }

    private record Reading(Snapshot snapshot, boolean failed)
    {
    }

    private final DSLContext database;
    private final Clock clock;
    private final boolean enabled;
    private final Counter failures;
    private volatile Reading reading = new Reading(null, false);

    StatusInventory(DSLContext database, MeterRegistry metrics, ObjectProvider<Clock> clock, Environment environment,
                    @Value("${portfolio.access.status-admin-group-id}") String adminGroupId)
    {
        this.database = database;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        enabled = !adminGroupId.isBlank() || ManagementPortType.get(environment) == ManagementPortType.DIFFERENT;
        failures = metrics.counter("portfolio.inventory.refresh.failures");
        gauge(metrics, "users", Totals::users);
        gauge(metrics, "workspaces", Totals::workspaces);
        gauge(metrics, "portfolios", Totals::portfolios);
        gauge(metrics, "securities", Totals::securities);
        gauge(metrics, "transactions", Totals::transactions);
        gauge(metrics, "pending.deletions", Totals::pendingDeletions);
        Gauge.builder("portfolio.database.size", this, inventory -> inventory.value(Totals::databaseBytes))
                        .baseUnit("bytes").register(metrics);
        Gauge.builder("portfolio.inventory.last.success.timestamp", this, inventory -> {
            var snapshot = inventory.reading.snapshot();
            return snapshot == null ? Double.NaN : snapshot.takenAt().getEpochSecond();
        }).baseUnit("seconds").register(metrics);
    }

    @Scheduled(initialDelayString = "${portfolio.status.inventory-initial-delay-ms:1000}", fixedDelay = 300_000)
    synchronized void refresh()
    {
        if (!enabled)
            return;
        try
        {
            var snapshot = database.transactionResult(configuration -> measure(DSL.using(configuration)));
            reading = new Reading(snapshot, false);
        }
        catch (RuntimeException e)
        {
            reading = new Reading(reading.snapshot(), true);
            failures.increment();
            LOG.warn("Could not measure the portfolio inventory ({})", e.getClass().getSimpleName());
        }
    }

    Status status()
    {
        var current = reading;
        var snapshot = current.snapshot();
        var users = roster(snapshot == null ? Map.of() : snapshot.workspaces());
        if (snapshot == null)
            return new Status(null, current.failed() ? State.FAILED : State.WAITING, null, users);
        boolean stale = current.failed() || clock.instant().isAfter(snapshot.takenAt().plus(MAX_AGE));
        return new Status(snapshot.takenAt(), stale ? State.STALE : State.CURRENT, snapshot.totals(), users);
    }

    private Snapshot measure(DSLContext connection)
    {
        connection.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY");
        connection.execute("SET LOCAL statement_timeout = '10s'");
        var totalsRow = connection.fetchSingle("""
                        SELECT count(*) AS users, count(pocket_id_missing_since) AS pending,
                               pg_database_size(current_database()) AS bytes
                          FROM users
                        """);
        var counts = connection.fetch(WORKSPACE_COUNTS).intoMap(row -> row.get("workspace_id", UUID.class),
                        row -> new Counts(row.get("portfolios", Long.class), row.get("securities", Long.class),
                                        row.get("transactions", Long.class), row.get("estimated_bytes", Long.class)));
        var sum = counts.values().stream().reduce(Counts.ZERO, Counts::plus);
        var totals = new Totals(totalsRow.get("users", Long.class), counts.size(), sum.portfolios(), sum.securities(),
                        sum.transactions(), totalsRow.get("bytes", Long.class), totalsRow.get("pending", Long.class));
        return new Snapshot(clock.instant(), totals, Map.copyOf(counts));
    }

    private List<User> roster(Map<UUID, Counts> counts)
    {
        var rowsByUser = database.select(USERS.ID, USERS.DISPLAY_NAME, USERS.EMAIL, USERS.LAST_LOGIN_AT,
                        POCKET_ID_MISSING_SINCE, WORKSPACES.ID, WORKSPACES.NAME).from(USERS)
                        .leftJoin(WORKSPACES).on(WORKSPACES.OWNER_USER_ID.eq(USERS.ID))
                        .orderBy(USERS.DISPLAY_NAME, USERS.ID, WORKSPACES.NAME).fetch().intoGroups(USERS.ID);
        return rowsByUser.values().stream().map(rows -> {
            var account = rows.getFirst();
            var workspaces = rows.stream().filter(row -> row.get(WORKSPACES.ID) != null)
                            .map(row -> new Workspace(row.get(WORKSPACES.ID), row.get(WORKSPACES.NAME),
                                            counts.get(row.get(WORKSPACES.ID))))
                            .toList();
            var sum = workspaces.stream().anyMatch(workspace -> workspace.counts() == null) ? null
                            : workspaces.stream().map(Workspace::counts).reduce(Counts.ZERO, Counts::plus);
            var missingSince = account.get(POCKET_ID_MISSING_SINCE);
            return new User(account.get(USERS.ID), account.get(USERS.DISPLAY_NAME), account.get(USERS.EMAIL),
                            account.get(USERS.LAST_LOGIN_AT).toInstant(),
                            missingSince == null ? null : missingSince.toInstant(), sum, workspaces);
        }).toList();
    }

    private void gauge(MeterRegistry registry, String name, ToLongFunction<Totals> getter)
    {
        Gauge.builder("portfolio.inventory." + name, this, inventory -> inventory.value(getter)).register(registry);
    }

    private double value(ToLongFunction<Totals> getter)
    {
        var snapshot = reading.snapshot();
        return snapshot == null ? Double.NaN : getter.applyAsLong(snapshot.totals());
    }
}
