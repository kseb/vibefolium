package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Users.USERS;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

import name.abuchen.portfolio.headless.db.tables.records.UsersRecord;

@Repository
class UserAccountRepository
{
    static final Field<OffsetDateTime> POCKET_ID_MISSING_SINCE = DSL.field(
                    DSL.name("users", "pocket_id_missing_since"), OffsetDateTime.class); //$NON-NLS-1$ //$NON-NLS-2$

    private final DSLContext database;

    UserAccountRepository(DSLContext database)
    {
        this.database = database;
    }

    UserAccount provision(String issuer, String subject, String email, String displayName)
    {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        return database.insertInto(USERS).set(USERS.ID, UUID.randomUUID()).set(USERS.OIDC_ISSUER, issuer)
                        .set(USERS.OIDC_SUBJECT, subject).set(USERS.EMAIL, email).set(USERS.DISPLAY_NAME, displayName)
                        .set(USERS.LAST_LOGIN_AT, now)
                        .set(USERS.VERSION, 0L)
                        .set(USERS.CREATED_AT, now).set(USERS.UPDATED_AT, now)
                        .onConflict(USERS.OIDC_ISSUER, USERS.OIDC_SUBJECT).doUpdate().set(USERS.EMAIL, email)
                        .set(USERS.DISPLAY_NAME, displayName).set(USERS.LAST_LOGIN_AT, now)
                        .set(USERS.UPDATED_AT, now).set(USERS.VERSION, USERS.VERSION.plus(1L)).returning()
                        .fetchOne(this::map);
    }

    Optional<UserAccount> find(UUID id)
    {
        return database.selectFrom(USERS).where(USERS.ID.eq(id)).fetchOptional(this::map);
    }

    List<UserAccount> findByIssuer(String issuer)
    {
        return database.selectFrom(USERS).where(USERS.OIDC_ISSUER.eq(issuer))
                        .orderBy(USERS.DISPLAY_NAME, USERS.ID).fetch(this::map);
    }

    void markMissingInPocketId(String issuer, String subject, Instant observedAt)
    {
        database.update(USERS).set(POCKET_ID_MISSING_SINCE, observedAt.atOffset(ZoneOffset.UTC))
                        .where(USERS.OIDC_ISSUER.eq(issuer).and(USERS.OIDC_SUBJECT.eq(subject)))
                        .and(POCKET_ID_MISSING_SINCE.isNull()).execute();
    }

    void clearMissingInPocketId(String issuer, String subject)
    {
        database.update(USERS).setNull(POCKET_ID_MISSING_SINCE)
                        .where(USERS.OIDC_ISSUER.eq(issuer).and(USERS.OIDC_SUBJECT.eq(subject)))
                        .and(POCKET_ID_MISSING_SINCE.isNotNull()).execute();
    }

    boolean missingInPocketIdSince(UUID id, Instant cutoff)
    {
        return database.fetchExists(USERS, USERS.ID.eq(id)
                        .and(POCKET_ID_MISSING_SINCE.le(cutoff.atOffset(ZoneOffset.UTC))));
    }

    boolean delete(UserAccount user)
    {
        return database.deleteFrom(USERS).where(USERS.ID.eq(user.id()).and(USERS.OIDC_ISSUER.eq(user.oidcIssuer()))
                        .and(USERS.OIDC_SUBJECT.eq(user.oidcSubject()))).execute() == 1;
    }

    private UserAccount map(UsersRecord record)
    {
        return new UserAccount(record.getId(), record.getOidcIssuer(), record.getOidcSubject(), record.getEmail(),
                        record.getDisplayName(),
                        record.getLastLoginAt(), record.getVersion());
    }
}
