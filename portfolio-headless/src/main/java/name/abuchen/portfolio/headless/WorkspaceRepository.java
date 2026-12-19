package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.JSONB;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

@Repository
class WorkspaceRepository
{
    private static final Field<JSONB> WEALTH_PROJECTION_SETTINGS = DSL.field(
                    DSL.name("workspaces", "wealth_projection_settings"), JSONB.class); //$NON-NLS-1$ //$NON-NLS-2$

    private final DSLContext database;
    private final ObjectMapper json;

    WorkspaceRepository(DSLContext database, ObjectMapper json)
    {
        this.database = database;
        this.json = json;
    }

    List<Workspace> findAllByOwner(UUID ownerId)
    {
        return database.selectFrom(WORKSPACES).where(WORKSPACES.OWNER_USER_ID.eq(ownerId))
                        .and(WORKSPACES.STORAGE_MODE.eq("DATABASE")) //$NON-NLS-1$
                        .orderBy(WORKSPACES.LAST_OPENED_AT.desc().nullsLast(), WORKSPACES.NAME.asc(), WORKSPACES.ID.asc())
                        .fetch(this::map);
    }

    List<UUID> findAllDatabaseIds()
    {
        return database.select(WORKSPACES.ID).from(WORKSPACES).where(WORKSPACES.STORAGE_MODE.eq("DATABASE")) //$NON-NLS-1$
                        .orderBy(WORKSPACES.ID.asc()).fetch(WORKSPACES.ID);
    }

    List<UUID> findIdsByOwner(UUID ownerId)
    {
        return database.select(WORKSPACES.ID).from(WORKSPACES).where(WORKSPACES.OWNER_USER_ID.eq(ownerId))
                        .fetch(WORKSPACES.ID);
    }

    Optional<Workspace> findById(UUID workspaceId)
    {
        return database.selectFrom(WORKSPACES).where(WORKSPACES.ID.eq(workspaceId))
                        .and(WORKSPACES.STORAGE_MODE.eq("DATABASE")).fetchOptional(this::map); //$NON-NLS-1$
    }

    Optional<Workspace> findByOwnerAndId(UUID ownerId, UUID workspaceId)
    {
        return database.selectFrom(WORKSPACES).where(ownedWorkspace(ownerId, workspaceId))
                        .fetchOptional(this::map);
    }

    Optional<Workspace> markOpened(UUID ownerId, UUID workspaceId)
    {
        var openedAt = DSL.field("clock_timestamp()", WORKSPACES.LAST_OPENED_AT.getDataType()); //$NON-NLS-1$
        return database.update(WORKSPACES).set(WORKSPACES.LAST_OPENED_AT, openedAt)
                        .where(ownedWorkspace(ownerId, workspaceId)).returning().fetchOptional().map(this::map);
    }

    Optional<Optional<WealthProjectionSettings>> wealthProjectionSettings(UUID ownerId, UUID workspaceId)
    {
        return database.select(WEALTH_PROJECTION_SETTINGS).from(WORKSPACES).where(ownedWorkspace(ownerId, workspaceId))
                        .fetchOptional(row -> Optional.ofNullable(row.value1()).map(this::readProjectionSettings));
    }

    boolean saveWealthProjectionSettings(UUID ownerId, UUID workspaceId, WealthProjectionSettings settings)
    {
        try
        {
            var value = JSONB.valueOf(json.writeValueAsString(settings));
            return database.update(WORKSPACES).set(WEALTH_PROJECTION_SETTINGS, value)
                            .where(ownedWorkspace(ownerId, workspaceId)).execute() == 1;
        }
        catch (JsonProcessingException e)
        {
            throw new IllegalStateException("Cannot serialize wealth projection settings", e); //$NON-NLS-1$
        }
    }

    private WealthProjectionSettings readProjectionSettings(JSONB value)
    {
        try
        {
            return json.readValue(value.data(), WealthProjectionSettings.class);
        }
        catch (JsonProcessingException e)
        {
            throw new IllegalStateException("Cannot read wealth projection settings", e); //$NON-NLS-1$
        }
    }

    boolean delete(UUID ownerId, UUID workspaceId)
    {
        return database.deleteFrom(WORKSPACES).where(ownedWorkspace(ownerId, workspaceId)).execute() == 1;
    }

    private Condition ownedWorkspace(UUID ownerId, UUID workspaceId)
    {
        return WORKSPACES.OWNER_USER_ID.eq(ownerId).and(WORKSPACES.ID.eq(workspaceId))
                        .and(WORKSPACES.STORAGE_MODE.eq("DATABASE")); //$NON-NLS-1$
    }

    Workspace createDatabase(UUID ownerId, String name, String baseCurrency)
    {
        UUID id = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        database.insertInto(WORKSPACES).set(WORKSPACES.ID, id).set(WORKSPACES.OWNER_USER_ID, ownerId)
                        .set(WORKSPACES.NAME, name).set(WORKSPACES.BASE_CURRENCY, baseCurrency)
                        .set(WORKSPACES.STORAGE_MODE, "DATABASE").setNull(WORKSPACES.LEGACY_DOCUMENT_ID) //$NON-NLS-1$
                        .set(WORKSPACES.DATA_VERSION, 0L).set(WORKSPACES.VERSION, 0L).set(WORKSPACES.CREATED_AT, now)
                        .set(WORKSPACES.UPDATED_AT, now).execute();
        return findByOwnerAndId(ownerId, id).orElseThrow();
    }

    private Workspace map(name.abuchen.portfolio.headless.db.tables.records.WorkspacesRecord record)
    {
        var lastOpenedAt = record.getLastOpenedAt();
        return new Workspace(record.getId(), record.getOwnerUserId(), record.getName(), record.getBaseCurrency(),
                        record.getStorageMode(), record.getLegacyDocumentId(), record.getDataVersion(),
                        record.getVersion(), lastOpenedAt == null ? null : lastOpenedAt.toInstant());
    }
}
