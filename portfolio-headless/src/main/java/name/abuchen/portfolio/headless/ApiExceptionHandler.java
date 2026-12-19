package name.abuchen.portfolio.headless;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.lang.Nullable;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import name.abuchen.portfolio.headless.ApiDtos.ApiError;
import name.abuchen.portfolio.headless.ApiDtos.DocumentSaveResult;

@RestControllerAdvice
public class ApiExceptionHandler
{
    private static final Logger LOG = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(DocumentAccessException.class)
    ResponseEntity<ApiError> handleDocumentAccess(DocumentAccessException exception)
    {
        HttpStatus status = exception.getState() == PortfolioDocumentService.State.PASSWORD_REQUIRED
                        ? HttpStatus.LOCKED
                        : HttpStatus.UNPROCESSABLE_ENTITY;
        String code = exception.getState() == PortfolioDocumentService.State.PASSWORD_REQUIRED
                        ? "DOCUMENT_PASSWORD_REQUIRED" : "DOCUMENT_LOAD_FAILED"; //$NON-NLS-1$ //$NON-NLS-2$
        return response(status, code, exception.getMessage());
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    ResponseEntity<ApiError> handleNotFound(ResourceNotFoundException exception)
    {
        return response(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", exception.getMessage()); //$NON-NLS-1$
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ApiError> handleMissingRoute(NoResourceFoundException exception)
    {
        return response(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "The requested API resource does not exist"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ApiError> handleInvalidArgument(IllegalArgumentException exception)
    {
        return response(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", exception.getMessage()); //$NON-NLS-1$
    }

    @ExceptionHandler(DuplicateSecurityIdentifierException.class)
    ResponseEntity<ApiError> handleDuplicateSecurity(DuplicateSecurityIdentifierException exception)
    {
        return response(HttpStatus.CONFLICT, "DUPLICATE_SECURITY_ISIN", exception.getMessage(),
                        Map.of("securityId", exception.securityId(), "securityName", exception.securityName()), Map.of());
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ApiError> handleConstraintViolation(DataIntegrityViolationException exception)
    {
        return response(HttpStatus.CONFLICT, "CONFLICT", //$NON-NLS-1$
                        "A portfolio with this name already exists for the current user"); //$NON-NLS-1$
    }

    @ExceptionHandler(QuoteUpdateInProgressException.class)
    ResponseEntity<ApiError> handleQuoteUpdateInProgress(QuoteUpdateInProgressException exception)
    {
        return response(HttpStatus.CONFLICT, "QUOTE_UPDATE_IN_PROGRESS", exception.getMessage()); //$NON-NLS-1$
    }

    @ExceptionHandler(DocumentOperationException.class)
    ResponseEntity<ApiError> handleDocumentOperation(DocumentOperationException exception)
    {
        DocumentSaveResult result = exception.getResult();
        return response(exception.getStatus(), "DOCUMENT_OPERATION_FAILED", exception.getMessage(), result, //$NON-NLS-1$
                        Map.of());
    }

    @ExceptionHandler(DocumentUploadException.class)
    ResponseEntity<ApiError> handleDocumentUpload(DocumentUploadException exception)
    {
        return response(exception.getStatus(), "DOCUMENT_UPLOAD_FAILED", exception.getMessage()); //$NON-NLS-1$
    }

    @ExceptionHandler(CsvImportException.class)
    ResponseEntity<ApiError> handleCsvImport(CsvImportException exception)
    {
        return response(exception.getStatus(), "CSV_IMPORT_FAILED", exception.getMessage()); //$NON-NLS-1$
    }

    @ExceptionHandler(CsvProfileException.class)
    ResponseEntity<ApiError> handleCsvProfile(CsvProfileException exception)
    {
        return response(exception.getStatus(), "CSV_PROFILE_FAILED", exception.getMessage()); //$NON-NLS-1$
    }

    @ExceptionHandler(WorkspaceRevisionConflictException.class)
    ResponseEntity<ApiError> handleWorkspaceRevisionConflict(WorkspaceRevisionConflictException exception)
    {
        return response(HttpStatus.CONFLICT, "WORKSPACE_REVISION_CONFLICT", exception.getMessage()); //$NON-NLS-1$
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ApiError> handleUploadTooLarge(MaxUploadSizeExceededException exception)
    {
        return response(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE", //$NON-NLS-1$
                        "Portfolio Performance file exceeds the upload limit"); //$NON-NLS-1$
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiError> handleInvalidParameter(MethodArgumentTypeMismatchException exception)
    {
        String parameter = exception.getName();
        String expected = exception.getRequiredType() != null
                        && (exception.getRequiredType().isPrimitive()
                                        || Number.class.isAssignableFrom(exception.getRequiredType()))
                                                        ? "an integer" : "YYYY-MM-DD"; //$NON-NLS-1$ //$NON-NLS-2$
        String message = "Invalid query parameter '" + parameter + "': expected " + expected; //$NON-NLS-1$ //$NON-NLS-2$
        return response(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message, null, //$NON-NLS-1$
                        Map.of(parameter, List.of(message)));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> handleInvalidBody(MethodArgumentNotValidException exception)
    {
        Map<String, List<String>> fields = new LinkedHashMap<>();
        exception.getBindingResult().getFieldErrors().forEach(error -> fields.computeIfAbsent(error.getField(),
                        key -> new java.util.ArrayList<>()).add(error.getDefaultMessage()));
        return response(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed", null, fields); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiError> handleUnreadableRequest(HttpMessageNotReadableException exception)
    {
        return response(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", //$NON-NLS-1$
                        "The request body is malformed or contains a value of the wrong type"); //$NON-NLS-1$
    }

    @ExceptionHandler(AsyncRequestNotUsableException.class)
    @Nullable
    ResponseEntity<ApiError> handleClientDisconnect(AsyncRequestNotUsableException exception)
    {
        // The response can no longer be written after the client has closed the connection.
        // Returning null mirrors Spring's own ResponseEntityExceptionHandler behavior.
        return null;
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> handleUnexpected(Exception exception)
    {
        LOG.error("Unhandled REST request failure", exception); //$NON-NLS-1$
        return response(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", //$NON-NLS-1$
                        "The request could not be completed due to an internal error"); //$NON-NLS-1$
    }

    private static ResponseEntity<ApiError> response(HttpStatus status, String code, String message)
    {
        return response(status, code, message, null, Map.of());
    }

    private static ResponseEntity<ApiError> response(HttpStatus status, String code, String message, Object details,
                    Map<String, List<String>> fieldErrors)
    {
        return ResponseEntity.status(status).body(new ApiError(code, message, details, fieldErrors));
    }
}
