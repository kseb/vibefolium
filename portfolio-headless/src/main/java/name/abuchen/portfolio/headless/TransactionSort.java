package name.abuchen.portfolio.headless;

enum TransactionSort
{
    DATE, IMPORTED, TYPE, DESCRIPTION, SHARES, AMOUNT;

    enum Direction
    {
        ASC, DESC
    }
}
