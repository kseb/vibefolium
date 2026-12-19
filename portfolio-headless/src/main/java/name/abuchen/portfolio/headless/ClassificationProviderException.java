package name.abuchen.portfolio.headless;

class ClassificationProviderException extends Exception
{
    enum Kind { UNSUPPORTED, AMBIGUOUS, REMOTE_ERROR, INVALID_RESPONSE }
    private final Kind kind;

    ClassificationProviderException(Kind kind, String message) { super(message); this.kind = kind; }
    ClassificationProviderException(Kind kind, String message, Throwable cause) { super(message, cause); this.kind = kind; }
    Kind kind() { return kind; }
}
