package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.ExceptionHandlerMethodResolver;

class ApiExceptionHandlerTest
{
    @Test
    void handlesClientDisconnectWithoutTryingToWriteAnotherResponse()
    {
        var resolver = new ExceptionHandlerMethodResolver(ApiExceptionHandler.class);
        var method = resolver.resolveMethod(new AsyncRequestNotUsableException("ServletOutputStream failed to write")); //$NON-NLS-1$

        assertThat(method).isNotNull();
        assertThat(method.getName()).isEqualTo("handleClientDisconnect"); //$NON-NLS-1$
        assertThat(new ApiExceptionHandler().handleClientDisconnect(
                        new AsyncRequestNotUsableException("ServletOutputStream failed to write"))).isNull(); //$NON-NLS-1$
    }
}
