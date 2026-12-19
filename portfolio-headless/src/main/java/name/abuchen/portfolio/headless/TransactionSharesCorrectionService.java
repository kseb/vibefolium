package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;
import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;
import static name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import org.jooq.DSLContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import name.abuchen.portfolio.headless.db.tables.records.TransactionLegsRecord;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.model.TransactionPair;
import name.abuchen.portfolio.money.CurrencyConverterImpl;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.snapshot.ClientSnapshot;

/**
 * Narrow manual data-repair workflow: correct only the share quantity of an
 * existing historical security transaction. The transaction is never recreated;
 * its economic-event/leg/PP identities and every unrelated field are preserved.
 */
@Service
class TransactionSharesCorrectionService
{
    private static final List<String> SUPPORTED_TYPES = List.of("BUY", "SELL", "DELIVERY_INBOUND", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    "DELIVERY_OUTBOUND"); //$NON-NLS-1$

    record PreviewRequest(BigDecimal shares) {}

    record CorrectionRequest(BigDecimal shares, String reason) {}

    record Preview(long dataVersion, String transactionId, String securityName, LocalDateTime transactionDate,
                    String transactionType, BigDecimal currentShares, BigDecimal proposedShares, String portfolio,
                    String account, String note, String source, BigDecimal holdingBefore, BigDecimal holdingAfter,
                    boolean holdingBecomesZero) {}

    record Result(long dataVersion, String transactionId, UUID auditId) {}

    private record Resolved(String eventType, List<TransactionLegsRecord> legs, TransactionLegsRecord securityLeg,
                    String securityPpExternalId) {}

    private final DSLContext database;
    private final WorkspaceService workspaces;
    private final WorkspaceRevisionService revisions;
    private final DatabaseClientReconstructionService reconstruction;

    TransactionSharesCorrectionService(DSLContext database, WorkspaceService workspaces,
                    WorkspaceRevisionService revisions, DatabaseClientReconstructionService reconstruction)
    {
        this.database = database;
        this.workspaces = workspaces;
        this.revisions = revisions;
        this.reconstruction = reconstruction;
    }

    @Transactional(readOnly = true)
    Preview preview(UUID workspaceId, String transactionId, PreviewRequest request)
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        long proposedScaled = shareScaled(request == null ? null : request.shares());
        var versioned = reconstruction.reconstructCurrent(workspaceId);
        Client client = versioned.client();

        TransactionPair<?> pair = findPair(client, transactionId);
        PortfolioTransaction transaction = securityTransaction(pair);
        Security security = transaction.getSecurity();
        if (security == null)
            throw new IllegalArgumentException("Transaction has no security share quantity"); //$NON-NLS-1$

        long holdingBefore = holding(client, security);
        long holdingAfter = projectedHolding(client, transactionId, security.getUUID(), proposedScaled);

        return new Preview(versioned.dataVersion(), transactionId, security.getName(), transaction.getDateTime(),
                        transaction.getType().name(), BigDecimal.valueOf(transaction.getShares(), Values.Share.precision()),
                        BigDecimal.valueOf(proposedScaled, Values.Share.precision()), portfolioName(transaction, pair),
                        accountName(transaction), transaction.getNote(), transaction.getSource(),
                        BigDecimal.valueOf(holdingBefore, Values.Share.precision()),
                        BigDecimal.valueOf(holdingAfter, Values.Share.precision()), holdingAfter == 0);
    }

    @Transactional
    Result correct(UUID workspaceId, String transactionId, long expectedDataVersion, CorrectionRequest request)
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        revisions.validateExpected(workspaceId, expectedDataVersion);
        long proposedScaled = shareScaled(request == null ? null : request.shares());

        Resolved resolved = resolveEvent(workspaceId, transactionId);
        long currentScaled = resolved.securityLeg().getSharesScaled();
        if (currentScaled == proposedScaled)
            return new Result(expectedDataVersion, resolved.securityLeg().getPpExternalId(), null);

        UUID auditId = audit(workspaceId, resolved, currentScaled, proposedScaled, reason(request));
        for (TransactionLegsRecord leg : resolved.legs())
            database.update(TRANSACTION_LEGS).set(TRANSACTION_LEGS.SHARES_SCALED, proposedScaled)
                            .set(TRANSACTION_LEGS.VERSION, leg.getVersion() + 1).where(TRANSACTION_LEGS.ID.eq(leg.getId()))
                            .execute();

        return new Result(revisions.advance(workspaceId), resolved.securityLeg().getPpExternalId(), auditId);
    }

    private Resolved resolveEvent(UUID workspaceId, String transactionId)
    {
        TransactionLegsRecord leg = database.selectFrom(TRANSACTION_LEGS)
                        .where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId))
                        .and(TRANSACTION_LEGS.PP_EXTERNAL_ID.eq(transactionId)).fetchOne();
        if (leg == null)
            throw new ResourceNotFoundException("Transaction not found: " + transactionId); //$NON-NLS-1$
        String eventType = database.select(ECONOMIC_EVENTS.EVENT_TYPE).from(ECONOMIC_EVENTS)
                        .where(ECONOMIC_EVENTS.ID.eq(leg.getEventId())).fetchOne(ECONOMIC_EVENTS.EVENT_TYPE);
        if (eventType == null || !SUPPORTED_TYPES.contains(eventType))
            throw new IllegalArgumentException("Only BUY, SELL, DELIVERY_INBOUND and DELIVERY_OUTBOUND transactions support quantity correction"); //$NON-NLS-1$

        List<TransactionLegsRecord> legs = database.selectFrom(TRANSACTION_LEGS)
                        .where(TRANSACTION_LEGS.EVENT_ID.eq(leg.getEventId())).orderBy(TRANSACTION_LEGS.RANK).fetch();
        TransactionLegsRecord securityLeg = legs.stream().filter(item -> "PORTFOLIO".equals(item.getLegKind())) //$NON-NLS-1$
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Transaction has no security share quantity")); //$NON-NLS-1$
        if (securityLeg.getSecurityId() == null)
            throw new IllegalArgumentException("Transaction has no security share quantity"); //$NON-NLS-1$
        String securityExternalId = database.select(SECURITIES.PP_EXTERNAL_ID).from(SECURITIES)
                        .where(SECURITIES.ID.eq(securityLeg.getSecurityId())).fetchOne(SECURITIES.PP_EXTERNAL_ID);
        return new Resolved(eventType, legs, securityLeg, securityExternalId);
    }

    private UUID audit(UUID workspaceId, Resolved resolved, long oldScaled, long newScaled, String reason)
    {
        UUID id = UUID.randomUUID();
        database.insertInto(org.jooq.impl.DSL.table(org.jooq.impl.DSL.name("transaction_shares_audit"))) //$NON-NLS-1$
                        .columns(org.jooq.impl.DSL.field("id"), org.jooq.impl.DSL.field("workspace_id"), //$NON-NLS-1$ //$NON-NLS-2$
                                        org.jooq.impl.DSL.field("transaction_pp_external_id"), //$NON-NLS-1$
                                        org.jooq.impl.DSL.field("security_pp_external_id"), //$NON-NLS-1$
                                        org.jooq.impl.DSL.field("old_shares_scaled"), //$NON-NLS-1$
                                        org.jooq.impl.DSL.field("new_shares_scaled"), org.jooq.impl.DSL.field("user_id"), //$NON-NLS-1$ //$NON-NLS-2$
                                        org.jooq.impl.DSL.field("reason")) //$NON-NLS-1$
                        .values(id, workspaceId, resolved.securityLeg().getPpExternalId(), resolved.securityPpExternalId(),
                                        oldScaled, newScaled, WorkspaceService.currentUserId(), reason)
                        .execute();
        return id;
    }

    private static TransactionPair<?> findPair(Client client, String transactionId)
    {
        return client.getAllTransactions().stream()
                        .filter(pair -> transactionId.equals(pair.getTransaction().getUUID())).findFirst()
                        .orElseThrow(() -> new ResourceNotFoundException("Transaction not found: " + transactionId)); //$NON-NLS-1$
    }

    private static PortfolioTransaction securityTransaction(TransactionPair<?> pair)
    {
        Transaction transaction = pair.getTransaction();
        if (!(transaction instanceof PortfolioTransaction portfolio))
            throw new IllegalArgumentException("Only the security transaction of a buy/sell or delivery supports quantity correction"); //$NON-NLS-1$
        if (portfolio.getType() != PortfolioTransaction.Type.BUY && portfolio.getType() != PortfolioTransaction.Type.SELL
                        && portfolio.getType() != PortfolioTransaction.Type.DELIVERY_INBOUND
                        && portfolio.getType() != PortfolioTransaction.Type.DELIVERY_OUTBOUND)
            throw new IllegalArgumentException("Only BUY, SELL, DELIVERY_INBOUND and DELIVERY_OUTBOUND transactions support quantity correction"); //$NON-NLS-1$
        return portfolio;
    }

    private static String portfolioName(Transaction transaction, TransactionPair<?> pair)
    {
        if (transaction.getCrossEntry() instanceof BuySellEntry entry)
            return entry.getPortfolio().getName();
        if (pair.getOwner() instanceof Portfolio portfolio)
            return portfolio.getName();
        return null;
    }

    private static String accountName(Transaction transaction)
    {
        if (transaction.getCrossEntry() instanceof BuySellEntry entry)
            return entry.getAccount().getName();
        return null;
    }

    private static long holding(Client client, Security security)
    {
        var converter = new CurrencyConverterImpl(new ExchangeRateProviderFactory(client), client.getBaseCurrency());
        var position = ClientSnapshot.create(client, converter, java.time.LocalDate.now()).getJointPortfolio()
                        .getPositionsBySecurity().get(security);
        return position == null ? 0 : position.getShares();
    }

    private static long projectedHolding(Client client, String transactionPpId, String securityPpId, long proposedShares)
    {
        Client projected;
        try
        {
            projected = ClientFactory.duplicate(client);
        }
        catch (java.io.IOException e)
        {
            throw new IllegalStateException("Could not project the corrected holding", e); //$NON-NLS-1$
        }
        Transaction transaction = projected.getAllTransactions().stream().map(TransactionPair::getTransaction)
                        .filter(item -> transactionPpId.equals(item.getUUID())).findFirst().orElseThrow();
        transaction.setShares(proposedShares);
        if (transaction.getCrossEntry() != null)
            transaction.getCrossEntry().getCrossTransaction(transaction).setShares(proposedShares);
        Security security = projected.getSecurities().stream()
                        .filter(item -> securityPpId.equals(item.getUUID())).findFirst().orElseThrow();
        return holding(projected, security);
    }

    private static long shareScaled(BigDecimal shares)
    {
        if (shares == null)
            throw new IllegalArgumentException("A share quantity is required"); //$NON-NLS-1$
        if (shares.signum() < 0)
            throw new IllegalArgumentException("Shares must not be negative"); //$NON-NLS-1$
        if (shares.stripTrailingZeros().scale() > Values.Share.precision())
            throw new IllegalArgumentException("Shares support at most 8 decimal places"); //$NON-NLS-1$
        try
        {
            return shares.movePointRight(Values.Share.precision()).longValueExact();
        }
        catch (ArithmeticException e)
        {
            throw new IllegalArgumentException("Share quantity exceeds the supported range"); //$NON-NLS-1$
        }
    }

    private static String reason(CorrectionRequest request)
    {
        if (request == null || request.reason() == null || request.reason().isBlank())
            return null;
        return request.reason().strip();
    }
}
