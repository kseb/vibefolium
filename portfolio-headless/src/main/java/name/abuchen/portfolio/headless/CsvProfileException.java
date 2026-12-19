package name.abuchen.portfolio.headless;

import org.springframework.http.HttpStatus;

public class CsvProfileException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    private final HttpStatus status;

    CsvProfileException(HttpStatus status, String message)
    {
        super(message);
        this.status = status;
    }

    HttpStatus getStatus()
    {
        return status;
    }
}
