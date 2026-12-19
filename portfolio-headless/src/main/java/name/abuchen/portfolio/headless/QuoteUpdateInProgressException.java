package name.abuchen.portfolio.headless;

class QuoteUpdateInProgressException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    QuoteUpdateInProgressException(String message)
    {
        super(message);
    }
}
