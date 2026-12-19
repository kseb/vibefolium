package name.abuchen.portfolio.headless;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;

/**
 * Loads PP's PDFBox 1 adapter alongside the original legacy dependencies.
 * The application and PDFBox 3 continue to use the normal class loader.
 */
final class LegacyPdfText
{
    private static final String ADAPTER = "name.abuchen.portfolio.pdfbox1.PDFBox1Adapter";
    private static final String LEGACY_ROOT = "legacy-pdfbox/";
    private static final String[] LIBRARIES = { "pdfbox", "fontbox", "jempbox" };

    private LegacyPdfText()
    {
    }

    static String read(File file) throws IOException
    {
        try
        {
            return (String) Adapter.METHOD.invoke(Adapter.INSTANCE, file);
        }
        catch (InvocationTargetException e)
        {
            if (e.getCause() instanceof IOException failure)
                throw failure;
            throw new IllegalStateException("Legacy PP PDF adapter failed", e.getCause());
        }
        catch (IllegalAccessException e)
        {
            throw new IllegalStateException("Legacy PP PDF adapter is inaccessible", e);
        }
    }

    private static class Adapter
    {
        private static final Class<?> TYPE;
        private static final Object INSTANCE;
        private static final java.lang.reflect.Method METHOD;

        static
        {
            try
            {
                TYPE = new Loader().loadClass(ADAPTER);
                INSTANCE = TYPE.getConstructor().newInstance();
                METHOD = TYPE.getMethod("convertToText", File.class);
            }
            catch (ReflectiveOperationException e)
            {
                throw new IllegalStateException("Unable to initialize the legacy PP PDF adapter", e);
            }
        }
    }

    private static final class Loader extends ClassLoader
    {
        Loader()
        {
            super(LegacyPdfText.class.getClassLoader());
        }

        @Override
        protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException
        {
            String resource = name.replace('.', '/') + ".class";
            if (!name.equals(ADAPTER) && legacyPath(resource) == null)
                return super.loadClass(name, resolve);

            Class<?> type = findLoadedClass(name);
            if (type == null)
            {
                try (var input = getResourceAsStream(resource))
                {
                    if (input == null)
                        throw new ClassNotFoundException(name);
                    byte[] bytes = input.readAllBytes();
                    type = defineClass(name, bytes, 0, bytes.length);
                }
                catch (IOException e)
                {
                    throw new ClassNotFoundException(name, e);
                }
            }
            if (resolve)
                resolveClass(type);
            return type;
        }

        @Override
        public URL getResource(String name)
        {
            String legacy = legacyPath(name);
            return legacy == null ? super.getResource(name) : getParent().getResource(legacy);
        }

        private static String legacyPath(String resource)
        {
            for (String library : LIBRARIES)
            {
                if (resource.startsWith("org/apache/" + library + "/"))
                    return LEGACY_ROOT + library + "/" + resource;
            }
            return null;
        }
    }
}
