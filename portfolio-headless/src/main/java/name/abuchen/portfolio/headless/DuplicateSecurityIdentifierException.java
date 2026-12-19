package name.abuchen.portfolio.headless;

class DuplicateSecurityIdentifierException extends RuntimeException
{
    private final String securityId;
    private final String securityName;

    DuplicateSecurityIdentifierException(String securityId, String securityName)
    {
        super("Another security in this workspace already uses this ISIN: " + securityName
                        + ". Review a merge to combine their histories.");
        this.securityId = securityId;
        this.securityName = securityName;
    }

    String securityId() { return securityId; }
    String securityName() { return securityName; }
}
