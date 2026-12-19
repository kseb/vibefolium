package name.abuchen.portfolio.headless;

import java.time.Instant;
import java.util.UUID;

record Workspace(UUID id, UUID ownerUserId, String name, String baseCurrency, String storageMode,
                String legacyDocumentId, long dataVersion, long version, Instant lastOpenedAt)
{
}
