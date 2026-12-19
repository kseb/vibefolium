package name.abuchen.portfolio.headless;

import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Pattern;

import name.abuchen.portfolio.datatransfer.csv.CSVImporter.DateField;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.FieldFormat;

/**
 * Selects dotted numeric dates by year position and width. PP's DateField
 * guesser uses a lenient, locale-dependent parser. The adapter still hands the
 * parsed Date to PP's CSV extractor for transaction creation.
 */
final class CsvDottedDates
{
    private enum Layout
    {
        YEAR_FIRST("[0-9]{4}\\.[0-9]{1,2}\\.[0-9]{1,2}", "uuuu.M.d", "yyyy.MM.dd"),
        DAY_FIRST("[0-9]{1,2}\\.[0-9]{1,2}\\.[0-9]{4}", "d.M.uuuu", "dd.MM.yyyy"),
        SHORT_YEAR("[0-9]{1,2}\\.[0-9]{1,2}\\.[0-9]{2}", null, "dd.MM.yy");

        private final Pattern shape;
        private final DateTimeFormatter parser;
        private final String coreCode;

        Layout(String shape, String pattern, String coreCode)
        {
            this.shape = Pattern.compile(shape);
            this.parser = pattern == null ? null
                            : DateTimeFormatter.ofPattern(pattern, Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
            this.coreCode = coreCode;
        }
    }

    static final String PATTERN = String.join("|", Layout.YEAR_FIRST.shape.pattern(),
                    Layout.DAY_FIRST.shape.pattern(), Layout.SHORT_YEAR.shape.pattern());

    private CsvDottedDates()
    {
    }

    static FieldFormat format(DateField field, String sample)
    {
        Layout layout = layout(sample);
        if (layout == null)
            return null;

        FieldFormat core = field.getAvailableFieldFormats().stream()
                        .filter(format -> layout.coreCode.equals(format.getCode())).findFirst().orElseThrow();
        return new FieldFormat(core.getCode(), core.toString(), new SimpleDateFormat(core.toPattern(), Locale.ROOT)
        {
            private static final long serialVersionUID = 1L;

            @Override
            public Date parse(String source, ParsePosition position)
            {
                int start = position.getIndex();
                LocalDate date = CsvDottedDates.parse(source.substring(start));
                if (date == null)
                {
                    position.setErrorIndex(start);
                    return null;
                }
                position.setIndex(source.length());
                return Date.from(date.atStartOfDay(ZoneId.systemDefault()).toInstant());
            }
        });
    }

    static LocalDate parse(String value)
    {
        Layout layout = layout(value);
        if (layout == null)
            return null;
        String stripped = value.strip();
        if (layout == Layout.SHORT_YEAR)
        {
            // Keep PP's existing interpretation of a two-digit year.
            var format = new SimpleDateFormat(layout.coreCode, Locale.ROOT);
            format.setLenient(false);
            var position = new ParsePosition(0);
            Date parsed = format.parse(stripped, position);
            return parsed == null || position.getIndex() != stripped.length() ? null
                            : parsed.toInstant().atZone(ZoneId.systemDefault()).toLocalDate();
        }
        try
        {
            var date = LocalDate.parse(stripped, layout.parser);
            return date.getYear() > 0 ? date : null;
        }
        catch (DateTimeParseException e)
        {
            return null;
        }
    }

    private static Layout layout(String value)
    {
        if (value == null || value.indexOf('.') < 0)
            return null;
        String stripped = value.strip();
        for (Layout layout : Layout.values())
            if (layout.shape.matcher(stripped).matches())
                return layout;
        return null;
    }
}
