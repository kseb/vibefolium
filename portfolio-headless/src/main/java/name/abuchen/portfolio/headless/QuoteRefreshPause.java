package name.abuchen.portfolio.headless;

import java.time.LocalDate;

import org.jooq.Field;
import org.jooq.impl.DSL;

/** Web-only scheduling preference. It does not alter the reconstructed PP Security. */
@SuppressWarnings("nls")
record QuoteRefreshPause(String securityId, String name, String reason, LocalDate reviewOn)
{
    static final Field<Boolean> PAUSED = DSL.field(DSL.name("quote_refresh_paused"), Boolean.class);
    static final Field<String> REASON = DSL.field(DSL.name("quote_pause_reason"), String.class);
    static final Field<LocalDate> REVIEW_ON = DSL.field(DSL.name("quote_pause_review_on"), LocalDate.class);
}
