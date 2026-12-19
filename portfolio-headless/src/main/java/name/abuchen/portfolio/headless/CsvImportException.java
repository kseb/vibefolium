package name.abuchen.portfolio.headless;

import org.springframework.http.HttpStatus;

class CsvImportException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    private final HttpStatus status;

    CsvImportException(HttpStatus status, String message)
    {
        super(message);
        this.status = status;
    }

    HttpStatus getStatus()
    {
        return status;
    }
}
