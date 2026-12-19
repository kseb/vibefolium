package name.abuchen.portfolio.headless;

import org.springframework.http.HttpStatus;

class DocumentUploadException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    private final HttpStatus status;

    DocumentUploadException(HttpStatus status, String message)
    {
        super(message);
        this.status = status;
    }

    HttpStatus getStatus()
    {
        return status;
    }
}
