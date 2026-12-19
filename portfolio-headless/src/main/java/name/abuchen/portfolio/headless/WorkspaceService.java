package name.abuchen.portfolio.headless;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import name.abuchen.portfolio.headless.ApiDtos.WorkspaceInfo;

@Service
class WorkspaceService
{
    private final WorkspaceRepository workspaces;

    WorkspaceService(WorkspaceRepository workspaces)
    {
        this.workspaces = workspaces;
    }

    List<WorkspaceInfo> listForCurrentUser()
    {
        UUID userId = currentUserId();
        return workspaces.findAllByOwner(userId).stream().map(this::dto).toList();
    }

    WorkspaceInfo getForCurrentUser(UUID workspaceId)
    {
        return dto(getEntityForCurrentUser(workspaceId));
    }

    WorkspaceInfo markOpenedForCurrentUser(UUID workspaceId)
    {
        return workspaces.markOpened(currentUserId(), workspaceId).map(this::dto)
                        .orElseThrow(() -> workspaceNotFound(workspaceId));
    }

    void deleteForCurrentUser(UUID workspaceId)
    {
        if (!workspaces.delete(currentUserId(), workspaceId))
            throw workspaceNotFound(workspaceId);
    }

    Optional<WealthProjectionSettings> wealthProjectionSettings(UUID workspaceId)
    {
        return workspaces.wealthProjectionSettings(currentUserId(), workspaceId)
                        .orElseThrow(() -> workspaceNotFound(workspaceId));
    }

    void saveWealthProjectionSettings(UUID workspaceId, WealthProjectionSettings settings)
    {
        if (!workspaces.saveWealthProjectionSettings(currentUserId(), workspaceId, settings))
            throw workspaceNotFound(workspaceId);
    }

    @Transactional
    Workspace createDatabase(UUID ownerId, String name, String baseCurrency)
    {
        return workspaces.createDatabase(ownerId, name, baseCurrency);
    }

    Workspace getEntityForCurrentUser(UUID workspaceId)
    {
        return workspaces.findByOwnerAndId(currentUserId(), workspaceId)
                        .orElseThrow(() -> workspaceNotFound(workspaceId));
    }

    WorkspaceInfo dto(Workspace workspace)
    {
        return new WorkspaceInfo(workspace.id(), workspace.name(), workspace.baseCurrency(), workspace.dataVersion(),
                        workspace.version(), workspace.lastOpenedAt());
    }

    private static ResourceNotFoundException workspaceNotFound(UUID workspaceId)
    {
        return new ResourceNotFoundException("Workspace not found: " + workspaceId); //$NON-NLS-1$
    }

    static UUID currentUserId()
    {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof PortfolioOidcPrincipal principal))
            throw new AccessDeniedException("Authentication is required"); //$NON-NLS-1$
        return principal.localUserId();
    }
}
