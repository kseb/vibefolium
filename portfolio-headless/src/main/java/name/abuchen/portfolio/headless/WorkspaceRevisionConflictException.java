package name.abuchen.portfolio.headless;

class WorkspaceRevisionConflictException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    WorkspaceRevisionConflictException(String message)
    {
        super(message);
    }
}
