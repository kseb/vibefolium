package name.abuchen.portfolio.headless;

import org.springframework.http.HttpStatus;

import name.abuchen.portfolio.headless.ApiDtos.DocumentSaveResult;

class DocumentOperationException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    private final HttpStatus status;
    private final DocumentSaveResult result;

    DocumentOperationException(HttpStatus status, String message)
    {
        this(status, message, null);
    }

    DocumentOperationException(HttpStatus status, String message, DocumentSaveResult result)
    {
        super(message);
        this.status = status;
        this.result = result;
    }

    HttpStatus getStatus()
    {
        return status;
    }

    DocumentSaveResult getResult()
    {
        return result;
    }
}
