package name.abuchen.portfolio.headless;

public class PortfolioLoadException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    public PortfolioLoadException(String message)
    {
        super(message);
    }

    public PortfolioLoadException(String message, Throwable cause)
    {
        super(message, cause);
    }
}
