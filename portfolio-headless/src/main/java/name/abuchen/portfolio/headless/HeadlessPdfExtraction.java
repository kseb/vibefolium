package name.abuchen.portfolio.headless;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import name.abuchen.portfolio.datatransfer.Extractor;
import name.abuchen.portfolio.datatransfer.SecurityCache;
import name.abuchen.portfolio.datatransfer.pdf.PDFImportAssistant;
import name.abuchen.portfolio.datatransfer.pdf.PDFInputFile;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.pdfbox3.PDFBox3Adapter;

/**
 * Runtime adapter for PP at 99a2e07ec: PDFInputFile.convertPDFtoText calls the
 * OSGi-only PDFBox3Adapter.getPDFBoxVersion after successful text extraction.
 * Spring Boot has no OSGi bundle, so PDFImportAssistant.run cannot be used
 * there. Public PDFBox adapters and PDFInputFile.createTestCase preserve PP
 * extraction and text sanitization. The registry has no public accessor: one
 * guarded, compatibility-tested reflective read reuses the assistant's complete
 * registry. This adapter orchestrates existing extractors; it contains no bank
 * parsing rules.
 */
final class HeadlessPdfExtraction
{
    static List<Extractor> registry(Client client)
    {
        try
        {
            Field field = PDFImportAssistant.class.getDeclaredField("extractors");
            if (!field.trySetAccessible())
                throw new IllegalStateException("PP PDF registry is inaccessible");
            Object value = field.get(new PDFImportAssistant(client, List.of()));
            if (!(value instanceof List<?> list) || list.isEmpty()
                            || list.stream().anyMatch(e -> !(e instanceof Extractor)))
                throw new IllegalStateException("PP PDF registry contract changed");
            return list.stream().map(Extractor.class::cast).toList();
        }
        catch (ReflectiveOperationException e)
        {
            throw new IllegalStateException("PP PDF registry contract changed", e);
        }
    }

    static Map<Extractor, List<Extractor.Item>> extract(Client client, List<File> files,
                    Map<File, List<Exception>> errors)
    {
        var registry = registry(client);
        var cache = new SecurityCache(client);
        var result = new LinkedHashMap<Extractor, List<Extractor.Item>>();
        for (File file : files)
        {
            var messages = new ArrayList<Exception>();
            boolean found = false;
            try
            {
                String text = new PDFBox3Adapter().convertToText(file);
                found = extractText(registry, cache, file.getName(), text, result, messages);
                if (!found)
                {
                    try
                    {
                        found = extractText(registry, cache, file.getName(), LegacyPdfText.read(file),
                                        result, messages);
                    }
                    catch (IOException e)
                    {
                        messages.add(e);
                    }
                }
            }
            catch (IOException e)
            {
                messages.add(e);
            }
            var meaningful = messages.stream().filter(e -> !(e instanceof UnsupportedOperationException)).toList();
            if (found && !meaningful.isEmpty())
                errors.put(file, meaningful);
            if (!found)
            {
                errors.put(file, meaningful.isEmpty() ? List.of(new IOException(
                                "No supported statement text found; scans and unreadable encrypted PDFs cannot be imported"))
                                : meaningful);
            }
        }
        result.forEach((extractor, items) -> extractor.postProcessing(items));
        cache.addMissingSecurityItems(result);
        return result;
    }

    private static boolean extractText(List<Extractor> registry, SecurityCache cache, String name, String text,
                    Map<Extractor, List<Extractor.Item>> result, List<Exception> messages)
    {
        var input = PDFInputFile.createTestCase(name, text).getFirst();
        for (var extractor : registry)
        {
            var attempt = new ArrayList<Exception>();
            var items = extractor.extract(cache, input, attempt);
            if (!items.isEmpty())
            {
                messages.clear();
                messages.addAll(attempt);
                result.computeIfAbsent(extractor, ignored -> new ArrayList<>()).addAll(items);
                return true;
            }
            messages.addAll(attempt);
        }
        return false;
    }
}
