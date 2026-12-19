package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;

/** Narrow, stateless boundary for one uploaded Portfolio Performance artifact. */
@Service
class PortfolioFileImportService
{
    private final long maxUploadBytes;

    PortfolioFileImportService(PortfolioProperties properties)
    {
        configureHeadlessPlatform();
        this.maxUploadBytes = properties.maxUploadBytes();
    }

    Client load(MultipartFile upload, String password)
    {
        if (upload == null || upload.isEmpty())
            throw error(HttpStatus.BAD_REQUEST, "Select a non-empty Portfolio Performance file"); //$NON-NLS-1$
        if (upload.getSize() > maxUploadBytes)
            throw error(HttpStatus.PAYLOAD_TOO_LARGE, "Portfolio Performance file exceeds the upload limit"); //$NON-NLS-1$

        String extension = extension(upload.getOriginalFilename());
        Path temporary = null;
        char[] secret = password == null || password.isEmpty() ? null : password.toCharArray();
        try
        {
            temporary = Files.createTempFile("portfolio-import-", extension); //$NON-NLS-1$
            upload.transferTo(temporary);
            Client client = ClientFactory.load(temporary.toFile(), secret, new NullProgressMonitor());
            validate(client);
            return client;
        }
        catch (DocumentUploadException e)
        {
            throw e;
        }
        catch (IOException | RuntimeException e)
        {
            String message = message(e).toLowerCase(Locale.ROOT);
            if (message.contains("password") || message.contains("kennwort")) //$NON-NLS-1$ //$NON-NLS-2$
                throw error(HttpStatus.LOCKED, secret == null
                                ? "The Portfolio Performance file is encrypted and requires a password" //$NON-NLS-1$
                                : "The Portfolio Performance password is incorrect"); //$NON-NLS-1$
            throw error(HttpStatus.UNPROCESSABLE_ENTITY,
                            "The uploaded file is not a valid supported Portfolio Performance file"); //$NON-NLS-1$
        }
        finally
        {
            if (secret != null)
                Arrays.fill(secret, '\0');
            if (temporary != null)
                try
                {
                    Files.deleteIfExists(temporary);
                }
                catch (IOException ignore)
                {
                    // The artifact is never registered as application data. The OS can clean a rare failed temp delete.
                }
        }
    }

    private static void validate(Client client)
    {
        if (client == null || client.getBaseCurrency() == null || client.getAccounts() == null
                        || client.getPortfolios() == null || client.getSecurities() == null
                        || client.getTaxonomies() == null)
            throw error(HttpStatus.UNPROCESSABLE_ENTITY, "The Portfolio Performance model is incomplete"); //$NON-NLS-1$
    }

    private static String extension(String fileName)
    {
        if (fileName == null)
            return ".tmp"; //$NON-NLS-1$
        String lower = fileName.toLowerCase(Locale.ROOT);
        for (String supported : new String[] { ".xml", ".portfolio", ".zip" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            if (lower.endsWith(supported))
                return supported;
        throw error(HttpStatus.BAD_REQUEST, "Supported filename extensions are .xml, .portfolio, and .zip"); //$NON-NLS-1$
    }

    private static String message(Throwable throwable)
    {
        StringBuilder message = new StringBuilder();
        for (Throwable current = throwable; current != null; current = current.getCause())
            if (current.getMessage() != null)
                message.append(' ').append(current.getMessage());
        return message.toString();
    }

    private static DocumentUploadException error(HttpStatus status, String message)
    {
        return new DocumentUploadException(status, message);
    }

    static void configureHeadlessPlatform()
    {
        if (System.getProperty("osgi.os") != null) //$NON-NLS-1$
            return;
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT); //$NON-NLS-1$ //$NON-NLS-2$
        System.setProperty("osgi.os", osName.contains("mac") ? "macosx" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        : osName.contains("win") ? "win32" : "linux"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }
}
