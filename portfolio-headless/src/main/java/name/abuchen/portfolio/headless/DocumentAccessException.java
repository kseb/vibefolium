package name.abuchen.portfolio.headless;

public class DocumentAccessException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    private final PortfolioDocumentService.State state;

    public DocumentAccessException(PortfolioDocumentService.State state, String message)
    {
        super(message);
        this.state = state;
    }

    public PortfolioDocumentService.State getState()
    {
        return state;
    }
}
