// Each entry contains English and German. Keep transport values and entity names out of this catalog.
const messages: Record<string, readonly [string, string]> = {
  "projection_target": ["Target date", "Zieldatum"],
  "projection_on": ["Projected wealth on {{date}}", "Prognostiziertes Vermögen am {{date}}"],
  "projection_range": ["Select a future date within 100 years.", "Wähle ein zukünftiges Datum innerhalb der nächsten 100 Jahre."],
  "taxonomy_calculated_values": ["Classification values calculated with Portfolio Performance.", "Klassifizierungswerte, berechnet mit Portfolio Performance."],
  "taxonomy_managed_group": ["Managed by vibefolium", "Von vibefolium verwaltet"],
  "taxonomy_own_group": ["Own classifications", "Eigene Klassifizierungen"],
  "taxonomy_currency_basis": ["Based on account and security quote currencies.", "Nach Kontowährung und Kurswährung der Wertpapiere."],
  "taxonomy_instrument_type": ["Instrument type", "Wertpapierart"],
  "taxonomy_category_etfs": ["ETFs", "ETFs"],
  "taxonomy_category_bonds": ["Bonds", "Anleihen"],
  "taxonomy_category_etc_etn": ["ETCs and ETNs", "ETCs und ETNs"],
  "taxonomy_category_instrument_derivatives": ["Derivatives", "Derivate"],
  "taxonomy_category_cryptocurrencies": ["Cryptocurrencies", "Kryptowährungen"],
  "taxonomy_instrument_profile": ["Instrument profile", "Anlageprofil"],
  "taxonomy_instrument_basis": ["Based on security details and existing classifications.", "Aus Wertpapierdaten und bestehenden Klassifizierungen abgeleitet."],
  "taxonomy_category_cash_accounts": ["Cash accounts", "Geldkonten"],
  "taxonomy_category_global_broad_market_funds": ["Global broad-market funds", "Globale marktbreite Fonds"],
  "taxonomy_category_regional_broad_market_funds": ["Regional broad-market funds", "Regionale marktbreite Fonds"],
  "taxonomy_category_country_broad_market_funds": ["Single-country broad-market funds", "Marktbreite Länderfonds"],
  "taxonomy_category_sector_funds": ["Sector funds", "Branchenfonds"],
  "taxonomy_category_thematic_funds": ["Thematic funds", "Themenfonds"],
  "taxonomy_category_other_funds": ["Other funds", "Sonstige Fonds"],
  "taxonomy_category_individual_stocks": ["Individual stocks", "Einzelaktien"],
  "taxonomy_category_derivatives": ["Derivatives and leveraged products", "Derivate und Hebelprodukte"],
  "taxonomy_category_equity": ["Equity", "Aktien"],
  "taxonomy_category_fixed_income": ["Fixed Income", "Festverzinsliche Anlagen"],
  "taxonomy_category_commodity": ["Commodity", "Rohstoffe"],
  "taxonomy_category_real_estate": ["Real Estate", "Immobilien"],
  "taxonomy_category_crypto": ["Crypto", "Kryptowährungen"],
  "taxonomy_category_other": ["Other", "Sonstige"],
  "taxonomy_category_north_america": ["North America", "Nordamerika"],
  "taxonomy_category_latin_america": ["Latin America", "Lateinamerika"],
  "taxonomy_category_europe": ["Europe", "Europa"],
  "taxonomy_category_asia_pacific": ["Asia Pacific", "Asien-Pazifik"],
  "taxonomy_category_middle_east": ["Middle East", "Naher Osten"],
  "taxonomy_category_africa": ["Africa", "Afrika"],
  "taxonomy_category_communication": ["Communication Services", "Kommunikationsdienste"],
  "taxonomy_category_discretionary": ["Consumer Discretionary", "Zyklischer Konsum"],
  "taxonomy_category_staples": ["Consumer Staples", "Basiskonsumgüter"],
  "taxonomy_category_energy": ["Energy", "Energie"],
  "taxonomy_category_financials": ["Financials", "Finanzwesen"],
  "taxonomy_category_health": ["Health Care", "Gesundheitswesen"],
  "taxonomy_category_industrials": ["Industrials", "Industrie"],
  "taxonomy_category_it": ["Information Technology", "Informationstechnologie"],
  "taxonomy_category_materials": ["Materials", "Grundstoffe"],
  "taxonomy_category_utilities": ["Utilities", "Versorger"],
  "taxonomy_own": ["Own classification", "Eigene Klassifizierung"],
  "taxonomy_managed_description": ["vibefolium updates assignments for securities with automatic mode enabled.", "vibefolium aktualisiert Zuordnungen für Wertpapiere, bei denen die Automatik aktiv ist."],
  "taxonomy_delete": ["Delete classification", "Klassifizierung löschen"],
  "taxonomy_delete_confirm": ["Delete “{{name}}” and its categories, assignments and targets?", "„{{name}}“ samt Kategorien, Zuordnungen und Zielgewichten löschen?"],
  "taxonomy_delete_protected": ["vibefolium-managed classifications are protected from deletion.", "Von vibefolium verwaltete Klassifizierungen sind löschgeschützt."],
  "taxonomy_delete_conflict": ["The portfolio changed. Review the classification and confirm deletion again.", "Das Portfolio hat sich geändert. Prüfe die Klassifizierung und bestätige das Löschen erneut."],
  "taxonomy_delete_failed": ["The classification could not be deleted.", "Die Klassifizierung konnte nicht gelöscht werden."],
  "classification_ai_research_again": ["Research again with AI", "Mit KI neu recherchieren"],
  "classification_ai_current": ["Current assignment", "Bisherige Zuordnung"],
  "classification_ai_proposed": ["Proposed assignment", "Vorgeschlagene Zuordnung"],
  "classification_ai_replace": ["Replace assignment", "Zuordnung ersetzen"],
  "classification_ai_no_replacement": ["No sourced replacement was found.", "Keine belegte Alternative gefunden."],
  "classification_ai_fixed": ["This category stays fixed until you turn automatic classification back on.", "Diese Kategorie bleibt fest zugeordnet, bis du die automatische Klassifizierung wieder einschaltest."],
  "classification_options": ["Details and options", "Details und Optionen"],
  "classification_ai_research": ["Research with AI", "Mit KI recherchieren"],
  "classification_ai_disclosure": ["Data sent to the search provider", "Daten für den Suchanbieter"],
  "classification_ai_recipient": ["Recipient", "Empfänger"],
  "classification_ai_search": ["Search the web", "Im Web suchen"],
  "classification_ai_searching": ["Searching the web for classifications…", "Klassifizierungen werden im Web recherchiert …"],
  "classification_ai_no_results": ["No sourced suggestions for the open classifications.", "Keine belegten Vorschläge für die offenen Klassifizierungen gefunden."],
  "classification_ai_preview": ["AI classification suggestions", "KI-Vorschläge für die Klassifizierung"],
  "classification_ai_as_of": ["As of", "Stichtag"],
  "classification_ai_sources": ["Sources", "Quellen"],
  "classification_ai_apply": ["Apply suggestions", "Vorschläge übernehmen"],
  "classification_ai_applying": ["Applying suggestions…", "Vorschläge werden übernommen …"],
  "classification_ai_applied": ["AI suggestions applied.", "KI-Vorschläge übernommen."],
  "classification_ai_provenance": ["AI web research", "KI-Webrecherche"],
  "classification_ai_changed": ["Classifications changed. Start a new AI search.", "Die Klassifizierungen haben sich geändert. Starte eine neue KI-Recherche."],
  "classification_ai_identifiers_changed": ["The data for AI search changed. Reload this security.", "Die Daten für die KI-Recherche haben sich geändert. Lade dieses Wertpapier erneut."],
  "classification_ai_expired": ["This AI preview has expired or changed. Start a new AI search.", "Die KI-Vorschau ist abgelaufen oder hat sich geändert. Starte eine neue Recherche."],
  "classification_ai_unavailable": ["AI classification research is unavailable.", "Die KI-Recherche ist nicht verfügbar."],
  "classification_ai_running": ["An AI search is already running for this security.", "Für dieses Wertpapier läuft bereits eine KI-Recherche."],
  "classification_ai_busy": ["AI search is busy. Try again shortly.", "Die KI-Recherche ist ausgelastet. Versuche es gleich erneut."],
  "classification_ai_timeout": ["The AI search timed out. Try again.", "Die KI-Recherche hat zu lange gedauert. Versuche es erneut."],
  "classification_eligible": ["Pending classification", "Ausstehend"],
  "classification_ai_no_search": ["The AI provider did not run a web search.", "Der KI-Anbieter hat keine Websuche ausgeführt."],
  "classification_ai_no_sources": ["The AI provider returned no verifiable web sources for this classification.", "Der KI-Anbieter hat für diese Klassifizierung keine überprüfbaren Webquellen geliefert."],
  "classification_ai_no_answer": ["The AI provider returned no complete classification.", "Der KI-Anbieter hat keine vollständige Klassifizierung geliefert."],
  "classification_ai_unreadable": ["The AI provider returned an unreadable classification.", "vibefolium konnte die Klassifizierung des KI-Anbieters nicht lesen."],
  "classification_ai_denied": ["The AI provider denied access. Check the API key and its permissions.", "Der KI-Anbieter hat den Zugriff verweigert. Prüfe den API-Schlüssel und seine Berechtigungen."],
  "classification_ai_limit": ["The AI provider reports a billing or usage limit. Try again later or check your provider account.", "Der KI-Anbieter meldet ein Abrechnungs- oder Nutzungslimit. Versuche es später erneut oder prüfe dein Anbieterkonto."],
  "classification_ai_model_unavailable": ["The configured AI model or endpoint is unavailable.", "Das konfigurierte KI-Modell oder der API-Endpunkt ist nicht verfügbar."],
  "classification_ai_rejected": ["The AI provider rejected the search request. Check the configured model and its web search support.", "Der KI-Anbieter hat die Anfrage abgelehnt. Prüfe, ob das konfigurierte Modell Websuche unterstützt."],
  "classification_ai_search_failed": ["The AI search provider could not complete the search.", "Der KI-Anbieter konnte die Suche nicht abschließen."],
  "classification_ai_apply_failed": ["AI classifications could not be applied.", "Die KI-Zuordnungen konnten nicht übernommen werden."],
  "quote_pause": ["Pause automatic quote updates", "Automatische Kursabrufe pausieren"],
  "quote_pause_reason": ["Pause reason (optional)", "Grund für die Pause (optional)"],
  "quote_pause_review_date": ["Review date (optional)", "Prüfdatum (optional)"],
  "quote_pause_help": ["Review dates appear in Data quality. Updates resume when you clear this setting.", "Prüfdaten erscheinen unter Datenqualität. Hebe die Pause hier auf, um Kursabrufe wieder zuzulassen."],
  "quote_paused_updates": ["Paused quote updates", "Pausierte Kursabrufe"],
  "quote_pause_review_due": ["Review due", "Prüfung fällig"],
  "quote_pause_review_on": ["Review on", "Prüfen am"],
  "security_table_search": ["Search securities", "Wertpapiere suchen"],
  "security_table_search_hint": ["Name, ticker, ISIN, WKN or currency", "Name, Ticker, ISIN, WKN oder Währung"],
  "security_table_error": ["The securities could not be loaded.", "Die Wertpapiere konnten nicht geladen werden."],
  "security_table_loading": ["Loading securities…", "Wertpapiere werden geladen…"],
  "security_table_empty": ["No securities match the current filters.", "Keine Wertpapiere entsprechen den aktuellen Filtern."],
  "system_status": ["System status", "Systemstatus"],
  "status_quote_updates": ["Quote updates", "Kursaktualisierungen"],
  "status_quote_current": ["Current quotes", "Aktuelle Kurse"],
  "status_quote_type": ["Quote type", "Kursart"],
  "status_quote_saved": ["Quotes saved", "Kursänderungen gespeichert"],
  "status_quote_success": ["Successful requests", "Erfolgreiche Abrufe"],
  "status_quote_failed": ["Requests with errors", "Abrufe mit Fehlern"],
  "status_quote_last_attempt": ["Last quote request", "Letzter Abruf"],
  "status_quote_last_saved": ["Last quote saved", "Letzte Speicherung"],
  "status_quote_count_period": ["Counts since the backend started.", "Zähler seit dem Backend-Start."],
  "status_quote_last_sweep": ["Last scheduled refresh finished", "Letzter geplanter Lauf beendet am"],
  "status_quote_issues": ["Recent unresolved quote issues", "Offene Kursprobleme"],
  "status_quote_affected": ["Affected securities", "Betroffene Wertpapiere"],
  "status_quote_issue_period": ["Last 24 hours", "Letzte 24 Stunden"],
  "status_quote_issue_limit": ["Showing the latest {{count}} issues.", "Die neuesten {{count}} Probleme werden angezeigt."],
  "status_quote_no_issues": ["No unresolved quote issues recorded in the last 24 hours.", "In den letzten 24 Stunden wurden keine offenen Kursprobleme erfasst."],
  "status_quote_last_known": ["Last known quote date", "Letztes bekanntes Kursdatum"],
  "status_quote_last_error": ["Last error", "Letzter Fehler"],
  "status_quote_problem": ["Problem", "Problem"],
  "status_quote_provider_error": ["Quote provider error", "Fehler beim Kursanbieter"],
  "status_quote_no_data": ["No usable quotes returned", "Keine verwendbaren Kurse erhalten"],
  "status_quote_invalid": ["Invalid quote data", "Ungültige Kursdaten"],
  "status_quote_auth": ["Quote provider sign-in required", "Anmeldung beim Kursanbieter erforderlich"],
  "status_quote_rate_limit": ["Quote provider rate limit", "Abruflimit des Kursanbieters"],
  "status_quote_scheduled": ["Scheduled refresh", "Geplanter Lauf"],
  "status_quote_demand": ["On demand", "Bei Bedarf"],
  "status_inventory_measured": ["Inventory measured", "Bestand erfasst am"],
  "status_inventory_waiting": ["Waiting for the first inventory measurement.", "Die erste Bestandsmessung steht noch aus."],
  "status_inventory_failed": ["Inventory measurement failed.", "Die Bestandsmessung ist fehlgeschlagen."],
  "status_inventory_stale": ["The inventory measurement is out of date.", "Die Bestandsdaten sind veraltet."],
  "status_loading": ["Loading system status…", "Systemstatus wird geladen …"],
  "status_refresh_failed": ["The system status could not be refreshed.", "Der Systemstatus konnte nicht aktualisiert werden."],
  "status_refresh": ["Refresh", "Aktualisieren"],
  "status_refreshing": ["Refreshing…", "Wird aktualisiert …"],
  "status_local_users": ["Local users", "Lokale Benutzer"],
  "status_no_users": ["No local users", "Keine lokalen Benutzer"],
  "status_workspaces": ["Workspaces", "Arbeitsbereiche"],
  "status_workspace": ["Workspace", "Arbeitsbereich"],
  "status_no_workspaces": ["No workspaces yet", "Noch keine Arbeitsbereiche"],
  "status_bookings": ["Bookings", "Buchungen"],
  "status_database": ["PostgreSQL database", "PostgreSQL-Datenbank"],
  "status_estimated_size": ["Estimated data size", "Geschätzte Datenmenge"],
  "status_estimate_note": ["Estimated data size is based on the workspace’s PostgreSQL rows.", "Die geschätzte Datenmenge basiert auf den PostgreSQL-Zeilen des Arbeitsbereichs."],
  "status_not_measured": ["Not measured yet", "Noch nicht erfasst"],
  "status_last_sign_in": ["Last sign-in", "Letzte Anmeldung"],
  "status_deletion_pending": ["Deletion pending since", "Löschung vorgemerkt seit"],
  "status_cleanup_jobs": ["Cleanup jobs", "Aufräumjobs"],
  "status_job": ["Job", "Job"],
  "status_last_run": ["Last run", "Letzter Lauf"],
  "status_last_success": ["Last success", "Letzter Erfolg"],
  "status_duration": ["Duration", "Dauer"],
  "status_removed": ["Removed", "Entfernt"],
  "status_errors": ["Errors", "Fehler"],
  "status_csv_sessions": ["CSV sessions", "CSV-Sessions"],
  "status_csv_batches": ["CSV batches", "CSV-Batches"],
  "status_pdf_sessions": ["PDF sessions", "PDF-Sessions"],
  "status_reconciliation_runs": ["Reconciliation runs", "Abgleichsvorgänge"],
  "status_pocket_id_accounts": ["Data of removed Pocket ID accounts", "Daten entfernter Pocket-ID-Konten"],
  "status_job_waiting": ["Waiting for first run", "Erster Lauf steht aus"],
  "status_job_running": ["Running", "Läuft"],
  "status_job_succeeded": ["Succeeded", "Erfolgreich"],
  "status_job_failed": ["Completed with errors", "Mit Fehlern beendet"],
  "benchmark_basis": ["Start of the virtual benchmark portfolio", "Start des virtuellen Benchmarkdepots"],
  "benchmark_period_start": ["From the reporting start", "Ab Berichtsstart"],
  "benchmark_since_inception": ["Since inception", "Seit Beginn"],
  "benchmark_shared_opening": ["Shared opening value", "Gemeinsamer Startwert"],
  "benchmark_period_method": ["Both portfolios start with the same value. Subsequent deposits and withdrawals are applied to the virtual portfolio.", "Beide Depots starten mit demselben Wert. Spätere Ein- und Auszahlungen werden im virtuellen Depot nachvollzogen."],
  "benchmark_inception_method": ["The virtual portfolio invests the same external cash flows since inception.", "Das virtuelle Depot berücksichtigt dieselben externen Zu- und Abflüsse seit Beginn."],
  "benchmark_costs_method": ["Distributions are included when reflected in the price series. The simulation adds no fees or taxes.", "Ausschüttungen fließen ein, wenn sie in der Kursreihe enthalten sind. Die Simulation setzt keine zusätzlichen Gebühren oder Steuern an."],
  "benchmark_negative_opening": ["The actual portfolio value is negative at the start of this period.", "Der tatsächliche Depotwert ist zu Beginn dieses Zeitraums negativ."],
  "benchmark_search": ["Search by name or ticker", "Nach Name oder Börsenticker suchen"],
  "benchmark_workspace": ["From workspace", "Aus dem Workspace"],
  "benchmark_searching": ["Searching benchmarks…", "Benchmarks werden gesucht …"],
  "benchmark_no_results": ["No benchmarks found.", "Keine Benchmarks gefunden."],
  "benchmark_search_unavailable": ["External benchmark search is temporarily unavailable.", "Die externe Benchmark-Suche ist vorübergehend nicht verfügbar."],
  "benchmark_quote_source": ["Yahoo Finance daily closing prices", "Tagesschlusskurse von Yahoo Finance"],
  "benchmark_downloading": ["Downloading benchmark prices…", "Benchmarkkurse werden geladen …"],
  "benchmark_quotes_unavailable": ["External benchmark prices are temporarily unavailable.", "Externe Benchmarkkurse sind vorübergehend nicht verfügbar."],
  "benchmark_first_quote": ["First available benchmark price", "Erster verfügbarer Benchmarkkurs am"],
  "risk_declines": ["Risk and declines", "Risiko und Rückgänge"],
  "drawdown_explanation": ["Drawdown shows how far performance fell from its previous high. Deposits and withdrawals are accounted for separately.", "Der Drawdown zeigt, wie stark die Wertentwicklung seit ihrem bisherigen Höchststand gefallen ist. Ein- und Auszahlungen sind dabei herausgerechnet."],
  "reporting_start_date": ["Start date", "Startdatum"],
  "reporting_end_date": ["End date", "Enddatum"],
  "reporting_range_error": ["Enter a start date before the end date. The end date must be on or before the valuation date.", "Das Startdatum muss vor dem Enddatum liegen. Das Enddatum darf höchstens dem Bewertungsdatum entsprechen."],
  "reporting_drag_hint": ["Drag across either chart to select a reporting period.", "Ziehe mit der Maus in einem der beiden Diagramme, um den Berichtszeitraum auszuwählen."],
  "virtual_benchmark": ["Virtual benchmark portfolio", "Virtuelles Benchmarkdepot"],
  "virtual_benchmark_price_date": ["Benchmark price date", "Benchmarkkurs vom"],
  "virtual_benchmark_actual_value": ["Actual portfolio value", "Tatsächlicher Depotwert"],
  "virtual_benchmark_value": ["Virtual portfolio value", "Virtueller Depotwert"],
  "virtual_benchmark_difference": ["Difference from actual portfolio", "Differenz zum tatsächlichen Depot"],
  "virtual_benchmark_chart": ["Actual and virtual portfolio value over time", "Tatsächlicher und virtueller Depotwert im Zeitverlauf"],
  "virtual_benchmark_no_flows": ["No external cash flows are available by the end of this period.", "Bis zum Ende dieses Zeitraums liegen keine externen Zahlungsflüsse vor."],
  "virtual_benchmark_missing_quotes": ["No benchmark price is available on or before the required date.", "Für den benötigten Tag oder davor liegt kein Benchmarkkurs vor."],
  "virtual_benchmark_missing_fx": ["A required exchange rate is unavailable.", "Ein benötigter Wechselkurs fehlt."],
  "virtual_benchmark_insufficient_value": ["A withdrawal exceeds the value of the virtual portfolio.", "Eine Auszahlung übersteigt den Wert des virtuellen Depots."],
  "Reviewed by AI": ["Reviewed by AI", "Von der KI geprüft"],
  "AI analysis complete. Review the proposed bookings and any open assignments.": ["AI analysis complete. Review the proposed bookings and any open assignments.", "KI-Analyse abgeschlossen. Prüfe die vorgeschlagenen Buchungen und offenen Zuordnungen."],
  "Retry AI analysis": ["Retry AI analysis", "KI-Analyse wiederholen"],
  "View sent excerpts": ["View sent excerpts", "Gesendete Ausschnitte ansehen"],
  "Holdings statement": ["Holdings statement", "Depotübersicht"],
  "All reported holding quantities match.": ["All reported holding quantities match.", "Alle ausgewiesenen Stückzahlen stimmen überein."],
  "Choose the portfolio for this holdings statement.": ["Choose the portfolio for this holdings statement.", "Wähle das Depot zu dieser Depotübersicht."],
  "The holdings statement has no unambiguous statement date.": ["The holdings statement has no unambiguous statement date.", "Die Depotübersicht enthält keinen eindeutigen Stichtag."],
  "No complete holding rows could be read.": ["No complete holding rows could be read.", "Es konnten keine vollständigen Depotpositionen gelesen werden."],
  "A position row needs a unique security identifier and a valid quantity.": ["A position row needs a unique security identifier and a valid quantity.", "Eine Depotposition braucht eine eindeutige Wertpapierkennung und eine gültige Stückzahl."],
  "A security occurs more than once in this holdings statement.": ["A security occurs more than once in this holdings statement.", "Ein Wertpapier erscheint mehrfach in der Depotübersicht."],
  "The holdings statement contains conflicting security identifiers.": ["The holdings statement contains conflicting security identifiers.", "Die Depotübersicht enthält widersprüchliche Wertpapierkennungen."],
  "The AI provider could not analyze this file. Retry the analysis.": ["The AI provider could not analyze this file. Retry the analysis.", "Der KI-Anbieter konnte diese Datei nicht analysieren. Wiederhole die Analyse."],
  "Use AI to interpret CSV files and text-based PDFs.": ["Use AI to interpret CSV files and text-based PDFs.", "Analysiere CSV-Dateien und PDFs mit Text per KI."],
  "Upload and analyze with AI": ["Upload and analyze with AI", "Hochladen und mit KI analysieren"],
  "The app server reads the files and sends selected financial excerpts, account and portfolio details, and matching security identifiers to the AI provider.": ["The app server reads the files and sends selected financial excerpts, account and portfolio details, and matching security identifiers to the AI provider.", "Der App-Server liest die Dateien und sendet ausgewählte Finanzausschnitte, Konto- und Depotangaben sowie passende Wertpapierkennungen an den KI-Anbieter."],
  "Prepare an explicit adjustment": ["Prepare an explicit adjustment", "Ausgleichsbuchung vorbereiten"],
  "AI assistant": ["AI assistant", "KI-Assistent"],
  "Reconcile data": ["Reconcile data", "Daten abgleichen"],
  "Only add new bookings": ["Only add new bookings", "Nur neue Buchungen hinzufügen"],
  "Reconcile with existing data": ["Reconcile with existing data", "Mit vorhandenen Daten abgleichen"],
  "Reconciliation checks balances and holdings and may propose changes to existing bookings.": ["Reconciliation checks balances and holdings and may propose changes to existing bookings.", "Der Abgleich prüft Salden und Bestände und kann Änderungen an vorhandenen Buchungen vorschlagen."],
  "Cancel reconciliation": ["Cancel reconciliation", "Abgleich abbrechen"],
  "Prepare import": ["Prepare import", "Import vorbereiten"],
  "Reconcile accounts and holdings": ["Reconcile accounts and holdings", "Konten und Depot abgleichen"],
  "Choose the workflow": ["Choose the workflow", "Ablauf wählen"],
  "Compare statements with your portfolio. This workflow runs locally.": ["Compare statements with your portfolio. This workflow runs locally.", "Gleiche Auszüge lokal mit deinem Portfolio ab."],
  "AI analysis is disabled.": ["AI analysis is disabled.", "Die KI-Analyse ist deaktiviert."],
  "The proposal becomes available once the AI has reviewed all readable files.": ["The proposal becomes available once the AI has reviewed all readable files.", "Der Vorschlag steht bereit, sobald die KI alle lesbaren Dateien geprüft hat."],
  "CSV and PDF documents": ["CSV and PDF documents", "CSV- und PDF-Dokumente"],
  "PDFs need a readable text layer.": ["PDFs need a readable text layer.", "PDFs brauchen eine lesbare Textebene."],
  "This PDF has no readable text. Use a text-based PDF or mark it as reference only.": ["This PDF has no readable text. Use a text-based PDF or mark it as reference only.", "Dieses PDF enthält keinen lesbaren Text. Lade ein PDF mit Textebene hoch oder verwende die Datei nur als Beleg."],
  "Prepare local preview": ["Prepare local preview", "Lokale Vorschau erstellen"],
  "Preparing…": ["Preparing…", "Wird vorbereitet …"],
  "Documents": ["Documents", "Dokumente"],
  "AI used": ["AI used", "KI verwendet"],
  "Portfolio": ["Portfolio", "Depot"],
  "Use only as evidence": ["Use only as evidence", "Nur als Beleg verwenden"],
  "CSV mapping": ["CSV mapping", "CSV-Zuordnung"],
  "Unassigned": ["Unassigned", "Nicht zugeordnet"],
  "Meaning of the amount column": ["Meaning of the amount column", "Bedeutung der Betragsspalte"],
  "After fees and taxes": ["After fees and taxes", "Nach Gebühren und Steuern"],
  "Before fees and taxes": ["Before fees and taxes", "Vor Gebühren und Steuern"],
  "Source lines": ["Source lines", "Belegzeilen"],
  "CSV table": ["CSV table", "CSV-Tabelle"],
  "Extracted PDF text": ["Extracted PDF text", "Extrahierter PDF-Text"],
  "Line number": ["Line number", "Zeilennummer"],
  "Column {{number}}": ["Column {{number}}", "Spalte {{number}}"],
  "Header on line {{number}}": ["Header on line {{number}}", "Kopfzeile in Zeile {{number}}"],
  "{{count}} line": ["{{count}} line", "{{count}} Zeile"],
  "{{count}} lines": ["{{count}} lines", "{{count}} Zeilen"],
  "Showing the first {{count}} of {{total}} source lines.": ["Showing the first {{count}} of {{total}} source lines.", "Die Vorschau zeigt die ersten {{count}} von {{total}} Belegzeilen."],
  "No text could be extracted from this PDF.": ["No text could be extracted from this PDF.", "Aus diesem PDF konnte kein Text ausgelesen werden."],
  "Update file assignments": ["Update file assignments", "Dateizuordnungen übernehmen"],
  "Cancel run": ["Cancel run", "Lauf abbrechen"],
  "Data for AI analysis": ["Data for AI analysis", "Daten für die KI-Analyse"],
  "Sent data": ["Sent data", "Gesendete Daten"],
  "Recipient": ["Recipient", "Empfänger"],
  "Analyze with AI": ["Analyze with AI", "Mit KI analysieren"],
  "Review the proposal": ["Review the proposal", "Vorschlag prüfen"],
  "Spin-off": ["Spin-off", "Kapitalmaßnahme"],
  "Acquisition cost unknown": ["Acquisition cost unknown", "Einstandswert unbekannt"],
  "Included in this proposal": ["Included in this proposal", "Im Vorschlag enthalten"],
  "Add this position adjustment to apply the full proposal.": ["Add this position adjustment to apply the full proposal.", "Füge den Bestandsabgleich hinzu, um den gesamten Vorschlag zu übernehmen."],
  "Add position adjustment": ["Add position adjustment", "Bestandsabgleich hinzufügen"],
  "Remove from proposal": ["Remove from proposal", "Aus Vorschlag entfernen"],
  "The uploads disagree about the number of shares in a spin-off.": ["The uploads disagree about the number of shares in a spin-off.", "Die Belege nennen unterschiedliche Stückzahlen für dieselbe Kapitalmaßnahme."],
  "Choose the cash account in the statement currency.": ["Choose the cash account in the statement currency.", "Wähle das Verrechnungskonto in der Währung des Auszugs."],
  "Add the security identified in the statement before importing its booking.": ["Add the security identified in the statement before importing its booking.", "Lege das im Auszug genannte Wertpapier an, damit die Buchung importiert werden kann."],
  "Several existing bookings may match this statement dividend.": ["Several existing bookings may match this statement dividend.", "Die vorhandenen Buchungen passen nicht eindeutig zur Dividende im Auszug."],
  "There is already a delivery for this security on the spin-off date.": ["There is already a delivery for this security on the spin-off date.", "Für dieses Wertpapier gibt es am Tag der Kapitalmaßnahme bereits eine Einbuchung."],
  "Statement": ["Statement", "Auszug"],
  "Before": ["Before", "Vorher"],
  "After": ["After", "Nachher"],
  "Expected": ["Expected", "Soll"],
  "Remaining difference": ["Remaining difference", "Verbleibende Differenz"],
  "Evidence": ["Evidence", "Beleg"],
  "Booking": ["Booking", "Buchung"],
  "No booking changes in this preview.": ["No booking changes in this preview.", "Diese Vorschau enthält keine Buchungsänderungen."],
  "Individual PDF suggestions": ["Individual PDF suggestions", "Einzelvorschläge aus PDFs"],
  "These suggestions are outside the preview until you add them.": ["These suggestions are outside the preview until you add them.", "Diese Vorschläge wirken sich erst auf die Vorschau aus, wenn du sie hinzufügst."],
  "Uploading also authorizes the automatic booking review. The same provider receives masked booking rows, related existing entries, and comparison balances. An additional model may review unresolved groups.": ["Uploading also authorizes the automatic booking review. The same provider receives masked booking rows, related existing entries, and comparison balances. An additional model may review unresolved groups.", "Mit dem Upload gibst du auch die automatische Buchungsprüfung frei. Derselbe Anbieter erhält maskierte Buchungszeilen, zugehörige vorhandene Buchungen und Vergleichssalden. Ein zusätzliches Modell kann ungeklärte Gruppen prüfen."],
  "This also authorizes automatic review of masked booking rows by the same provider.": ["This also authorizes automatic review of masked booking rows by the same provider.", "Damit gibst du auch die automatische Prüfung maskierter Buchungszeilen durch denselben Anbieter frei."],
  "Reviewing bookings with AI…": ["Reviewing bookings with AI…", "KI prüft die Buchungen …"],
  "View data sent for booking review": ["View data sent for booking review", "Gesendete Daten der Buchungsprüfung anzeigen"],
  "Review the new recipient before sending the bookings.": ["Review the new recipient before sending the bookings.", "Prüfe den neuen Empfänger, bevor du die Buchungen sendest."],
  "The automatic booking review failed. You can retry it from the preview.": ["The automatic booking review failed. You can retry it from the preview.", "Die automatische Buchungsprüfung ist fehlgeschlagen. Du kannst sie in der Vorschau erneut starten."],
  "Account transfers": ["Account transfers", "Kontoumbuchungen"],
  "No booking for this statement row": ["No booking for this statement row", "Keine Buchung zu dieser Belegzeile"],
  "Undo transfer link": ["Undo transfer link", "Verknüpfung zurücknehmen"],
  "Link as account transfer": ["Link as account transfer", "Als Umbuchung übernehmen"],
  "Transfer included automatically": ["Transfer included automatically", "Umbuchung automatisch in den Vorschlag übernommen"],
  "One of these bookings belongs to another transfer in the preview.": ["One of these bookings belongs to another transfer in the preview.", "Eine der Buchungen gehört in der Vorschau bereits zu einer anderen Umbuchung."],
  "Destination account IBAN matches": ["Destination account IBAN matches", "IBAN des Zielkontos stimmt überein"],
  "Shared booking reference": ["Shared booking reference", "Gemeinsame Buchungsreferenz"],
  "Matching transfer purpose": ["Matching transfer purpose", "Übereinstimmender Umbuchungszweck"],
  "Booking dates within three days": ["Booking dates within three days", "Buchungsdaten liegen höchstens drei Tage auseinander"],
  "exact amount": ["exact amount", "Gleicher Betrag"],
  "same currency": ["same currency", "Gleiche Währung"],
  "same booking date": ["same booking date", "Gleiches Buchungsdatum"],
  "matched with an existing workspace transaction": ["matched with an existing workspace transaction", "Treffer zu einer vorhandenen Buchung"],
  "unique matching counterpart": ["unique matching counterpart", "Eindeutige Gegenbuchung"],
  "description mentions the other account": ["description mentions the other account", "Verwendungszweck nennt das andere Konto"],
  "matching reference text": ["matching reference text", "Übereinstimmender Referenztext"],
  "Review all proposed bookings with AI": ["Review all proposed bookings with AI", "Alle vorgeschlagenen Buchungen mit KI prüfen"],
  "Data for the booking review": ["Data for the booking review", "Daten für die Buchungsprüfung"],
  "Model for unresolved groups": ["Model for unresolved groups", "Modell für ungeklärte Gruppen"],
  "Booking groups": ["Booking groups", "Buchungsgruppen"],
  "Send for booking review": ["Send for booking review", "Zur Buchungsprüfung senden"],
  "Booking review": ["Booking review", "Buchungsprüfung"],
  "Reviewed groups": ["Reviewed groups", "Geprüfte Gruppen"],
  "Escalated groups": ["Escalated groups", "Vertieft geprüfte Gruppen"],
  "Failed review requests left groups open": ["Failed review requests left groups open", "Wegen fehlgeschlagener Prüfung offene Gruppen"],
  "No booking conflicts found.": ["No booking conflicts found.", "Keine Buchungskonflikte gefunden."],
  "amt_edit": ["Edit amounts", "Beträge bearbeiten"],
  "amt_apply": ["Apply to preview", "In Vorschau übernehmen"],
  "amt_reset": ["Reset amount correction", "Betragskorrektur zurücksetzen"],
  "amt_override": ["Booking amount correction", "Betragskorrektur"],
  "amt_invalid": ["Invalid amount.", "Ungültiger Betrag."],
  "amt_unmatched": ["Reset the unmatched amount correction.", "Setze die nicht zugeordnete Betragskorrektur zurück."],
  "Gross amounts identified by the statement balances.": ["Gross amounts identified by the statement balances.", "Bruttobeträge anhand der Auszugssalden ermittelt."],
  "Verified correction included in the proposal.": ["Verified correction included in the proposal.", "Belegte Korrektur in der Vorschau berücksichtigt."],
  "Check the source lines to establish the actual booking effect.": ["Check the source lines to establish the actual booking effect.", "Die tatsächliche Buchungswirkung anhand der Belegzeilen klären."],
  "Remove existing booking": ["Remove existing booking", "Vorhandene Buchung entfernen"],
  "Set proposed booking aside": ["Set proposed booking aside", "Vorgeschlagene Buchung zurückstellen"],
  "Possible charge component": ["Possible charge component", "Möglicher Steuer- oder Gebührenbestandteil"],
  "Possible reversal": ["Possible reversal", "Mögliche Gegenbuchung"],
  "Possible separate booking": ["Possible separate booking", "Mögliche eigenständige Buchung"],
  "Unclear booking effect": ["Unclear booking effect", "Unklare Buchungswirkung"],
  "Model": ["Model", "Modell"],
  "Matched statement rows": ["Matched statement rows", "Abgeglichene Belegzeilen"],
  "Carried acquisition cost and unchanged holding": ["Carried acquisition cost and unchanged holding", "Fortgeführte Anschaffungskosten und gleicher Bestand"],
  "Resolve the open statement rows before applying changes.": ["Resolve the open statement rows before applying changes.", "Klär die offenen Belegzeilen vor der Übernahme."],
  "Resolve the import errors to see the proposed booking changes.": ["Resolve the import errors to see the proposed booking changes.", "Sobald die Importfehler geklärt sind, zeigt die App die geplanten Buchungsänderungen."],
  "Add to proposal": ["Add to proposal", "Zum Vorschlag hinzufügen"],
  "Apply changes": ["Apply changes", "Änderungen übernehmen"],
  "Refresh preview": ["Refresh preview", "Vorschau aktualisieren"],
  "Add a statement value or correction manually": ["Add a statement value or correction manually", "Auszugswert oder Korrektur manuell hinzufügen"],
  "Document": ["Document", "Dokument"],
  "Source line": ["Source line", "Belegzeile"],
  "Whole document": ["Whole document", "Gesamtes Dokument"],
  "Statement value": ["Statement value", "Auszugswert"],
  "Value type": ["Value type", "Werttyp"],
  "Account balance": ["Account balance", "Kontosaldo"],
  "Position quantity": ["Position quantity", "Stückzahl im Depot"],
  "Add statement value": ["Add statement value", "Auszugswert hinzufügen"],
  "Booking or correction": ["Booking or correction", "Buchung oder Korrektur"],
  "Action": ["Action", "Aktion"],
  "Name for a new security": ["Name for a new security", "Name für ein neues Wertpapier"],
  "Documented acquisition cost, if known": ["Documented acquisition cost, if known", "Belegter Einstandswert, falls bekannt"],
  "Counterparty account": ["Counterparty account", "Gegenkonto"],
  "Existing booking": ["Existing booking", "Vorhandene Buchung"],
  "Find bookings": ["Find bookings", "Buchungen suchen"],
  "Counterpart booking": ["Counterpart booking", "Gegenbuchung"],
  "Find counterpart bookings": ["Find counterpart bookings", "Gegenbuchungen suchen"],
  "Booking type": ["Booking type", "Buchungsart"],
  "Target portfolio": ["Target portfolio", "Zieldepot"],
  "New shares in ratio": ["New shares in ratio", "Neue Stücke im Verhältnis"],
  "Old shares in ratio": ["Old shares in ratio", "Alte Stücke im Verhältnis"],
  "Historical prices are already split-adjusted": ["Historical prices are already split-adjusted", "Historische Kurse sind bereits splitbereinigt"],
  "Replacement security": ["Replacement security", "Neues Wertpapier"],
  "New ISIN": ["New ISIN", "Neue ISIN"],
  "Acquisition cost to carry over": ["Acquisition cost to carry over", "Zu übertragender Einstandswert"],
  "ISIN or symbol": ["ISIN or symbol", "ISIN oder Symbol"],
  "Changes saved": ["Changes saved", "Änderungen gespeichert"],
  "Start another run": ["Start another run", "Neuen Lauf starten"],
  "The request could not be completed.": ["The request could not be completed.", "Die Anfrage konnte nicht abgeschlossen werden."],
  "CREATE": ["CREATE", "Buchung ergänzen"],
  "EDIT": ["EDIT", "Buchung korrigieren"],
  "DELETE": ["DELETE", "Buchung entfernen"],
  "LINK_TRANSFER": ["LINK_TRANSFER", "Umbuchung verknüpfen"],
  "CASH_ADJUSTMENT": ["CASH_ADJUSTMENT", "Saldoabgleich"],
  "POSITION_ADJUSTMENT": ["POSITION_ADJUSTMENT", "Bestandsabgleich"],
  "SPLIT": ["SPLIT", "Aktiensplit oder Zusammenlegung"],
  "EXCHANGE": ["EXCHANGE", "ISIN-Wechsel"],
  "shares": ["shares", "Stück"],
  "date": ["date", "Datum"],
  "value": ["value", "Betrag"],
  "currency": ["currency", "Währung"],
  "type": ["type", "Buchungsart"],
  "isin": ["isin", "ISIN"],
  "wkn": ["wkn", "WKN"],
  "tickerSymbol": ["tickerSymbol", "Symbol"],
  "fees": ["fees", "Gebühren"],
  "taxes": ["taxes", "Steuer"],
  "note": ["note", "Notiz"],
  "Choose the account or portfolio for this statement": ["Choose the account or portfolio for this statement", "Wähle das Konto oder Depot für diesen Auszug."],
  "PDF extraction is incomplete. Review its evidence or mark it as reference only.": ["PDF extraction is incomplete. Review its evidence or mark it as reference only.", "Das PDF konnte nicht vollständig gelesen werden. Prüfe den Beleg oder verwende das Dokument nur als Referenz."],
  "No complete cash booking rows could be read": ["No complete cash booking rows could be read", "Die App konnte keine vollständigen Kontobuchungen lesen."],
  "The AI provider could not process this request. Local editing remains available.": ["The AI provider could not process this request. Local editing remains available.", "Der KI-Anbieter konnte die Anfrage nicht verarbeiten. Du kannst lokal weiterarbeiten."],
  "workspace_last_opened": ["Last opened", "Zuletzt geöffnet"],
  "workspace_opening_unrecorded": ["No opening recorded yet", "Noch kein Öffnungszeitpunkt erfasst"],
  "workspace_delete": ["Delete portfolio", "Portfolio löschen"],
  "workspace_delete_named": ["Delete portfolio “{{name}}”", "Portfolio „{{name}}“ löschen"],
  "workspace_delete_confirm": ["Permanently delete “{{name}}” and all its data?", "„{{name}}“ und alle zugehörigen Daten dauerhaft löschen?"],
  "workspace_delete_error": ["The portfolio could not be deleted.", "Das Portfolio konnte nicht gelöscht werden."],
  "row_actions": ["Actions", "Aktionen"],
  "transaction_sort_column": ["Sort by {{column}}", "Sortieren nach {{column}}"],
  "transaction_sort_amount": ["Sort amount within each currency", "Betrag innerhalb jeder Währung sortieren"],
  "csv_confirm_review": ["3. Review import", "3. Import prüfen"],
  "csv_confirm_analysis": ["The files are analyzed using the selected date window before confirmation.", "Die Dateien werden vor der Bestätigung mit dem gewählten Zeitfenster analysiert."],
  "csv_mapping_applying": ["Applying mapping changes…", "Änderungen an der Zuordnung werden übernommen…"],
  "csv_mapping_pending": ["Mapping changes have not been applied.", "Änderungen an der Zuordnung wurden noch nicht übernommen."],
  "csv_type_edit_below": ["Edit transaction types below", "Buchungsarten weiter unten zuordnen"],
  "csv_type_unresolved": ["Unresolved", "Nicht zugeordnet"],
  "csv_detection_0": ["Amount detection: UNVERIFIED", "Betragsbedeutung ungeprüft – keine eindeutigen Zahlenbelege"],
  "csv_detection_1": ["Amount detection: DETECTED", "Betragsbedeutung anhand von Zahlenbelegen erkannt"],
  "csv_detection_2": ["Amount detection: FORMAT", "Betragsbedeutung durch das CSV-Format bestimmt"],
  "csv_detection_3": ["Amount detection: CONFLICT", "Widerspruch bei der Betragsbedeutung – bitte prüfen"],
  "csv_detection_4": ["Amount detection: MIXED", "Unterschiedliche Betragsbedeutungen – Datei aufteilen oder Zuordnung korrigieren"],
  "csv_detection_5": ["Charges already taken into account", "Abzüge/Zuschläge bereits berücksichtigt"],
  "csv_detection_6": ["Before charges", "Vor Gebühren und Steuern"],
  "csv_detection_7": ["CSV amount", "CSV-Betrag"],
  "csv_detection_8": ["Statement account identifier matches the account metadata", "Kontokennung im Dateikopf stimmt mit den Kontodaten überein"],
  "csv_detection_9": ["Account name matches the filename or statement heading", "Kontoname passt zum Dateinamen oder Dateikopf"],
  "csv_detection_10": ["Portfolio name matches the filename or statement heading", "Portfolioname passt zum Dateinamen oder Dateikopf"],
  "csv_detection_11": ["The matched account is the reference account of exactly one portfolio", "Das erkannte Konto ist Referenzkonto genau eines Portfolios"],
  "csv_detection_12": ["Reference account of the matched portfolio", "Referenzkonto des erkannten Portfolios"],
  "csv_detection_13": ["CSV rows use different amount meanings; split the file or correct the mapping", "CSV-Zeilen verwenden unterschiedliche Betragsbedeutungen. Datei aufteilen oder Zuordnung korrigieren."],
  "csv_detection_14": ["The selected CSV amount meaning conflicts with the labelled income amounts", "Die gewählte Betragsbedeutung widerspricht den bezeichneten Ertragsbeträgen."],
  "csv_charge_error_0": ["Text charge amount conflicts with the mapped charge amount", "Gebühren oder Steuern im Buchungstext widersprechen der zugeordneten CSV-Spalte."],
  "csv_charge_error_1": ["A labelled charge amount in the income text could not be read safely", "Ein bezeichneter Gebühren- oder Steuerbetrag im Buchungstext konnte nicht eindeutig gelesen werden."],
  "csv_charge_error_2": ["Text charge currency differs from the transaction currency", "Die Währung im Buchungstext stimmt nicht mit der Buchungswährung überein."],
  "csv_charge_error_3": ["Income gross amount, charges and CSV amount are inconsistent", "Bruttobetrag, Gebühren, Steuern und CSV-Betrag passen nicht zusammen."],
  "csv_charge_error_4": ["Income gross amount and CSV amount are inconsistent", "Bruttobetrag und CSV-Betrag passen nicht zusammen."],
  "csv_charge_error_5": ["Multiple gross income amounts require review", "Mehrere Bruttobeträge im Buchungstext müssen geprüft werden."],
  "csv_charge_error_6": ["A labelled income amount could not be read safely", "Ein bezeichneter Betrag im Buchungstext konnte nicht eindeutig gelesen werden."],
  "csv_type_ui_0": ["Upload files first, then review the account and portfolio for each file. Uploading and analysis do not modify the document.", "Dateien zuerst hochladen, danach Konto und Depot für jede Datei prüfen. Hochladen und Analyse verändern das Dokument nicht."],
  "csv_type_ui_1": ["Cash transfer (inbound)", "Kontoübertrag (Eingang)"],
  "csv_type_ui_2": ["Cash transfer (outbound)", "Kontoübertrag (Ausgang)"],
  "csv_type_ui_3": ["Portfolio transfer (inbound)", "Depotübertrag (Eingang)"],
  "csv_type_ui_4": ["Portfolio transfer (outbound)", "Depotübertrag (Ausgang)"],
  "csv_type_ui_5": ["Detect automatically", "Automatisch erkennen"],
  "csv_type_ui_6": ["Empty CSV value", "Leerer CSV-Wert"],
  "csv_type_ui_7": ["Portfolio Performance transaction type", "Portfolio-Performance-Buchungsart"],
  "csv_type_ui_8": ["Rows", "Zeilen"],
  "csv_type_ui_9": ["Transaction types explained", "Buchungsarten erklärt"],
  "csv_type_ui_10": ["Advanced: matching patterns", "Erweitert: Suchmuster"],
  "csv_type_ui_11": ["Exact value selections take priority over matching patterns. Automatic recognition handles other values.", "Die Auswahl für einen konkreten CSV-Wert hat Vorrang vor Suchmustern. Weitere Werte werden automatisch erkannt."],
  "csv_type_ui_12": ["Buy securities: holdings increase and the reference account is debited.", "Kauf von Wertpapieren: Der Bestand steigt und das Verrechnungskonto wird belastet."],
  "csv_type_ui_13": ["Sell securities: holdings decrease and the proceeds are credited to the reference account.", "Verkauf von Wertpapieren: Der Bestand sinkt und der Erlös wird dem Verrechnungskonto gutgeschrieben."],
  "csv_type_ui_14": ["Securities enter the portfolio without a purchase or a corresponding cash debit.", "Einlieferung: Wertpapiere gelangen ins Depot, ohne Kauf und ohne zugehörige Geldbelastung."],
  "csv_type_ui_15": ["Securities leave the portfolio without a sale or a corresponding cash credit.", "Auslieferung: Wertpapiere verlassen das Depot, ohne Verkauf und ohne zugehörige Geldgutschrift."],
  "csv_type_ui_16": ["Money enters the account; security holdings do not change.", "Einlage: Geld geht auf dem Konto ein; der Wertpapierbestand ändert sich nicht."],
  "csv_type_ui_17": ["Money leaves the account; security holdings do not change.", "Entnahme: Geld verlässt das Konto; der Wertpapierbestand ändert sich nicht."],
  "csv_type_ui_18": ["Income from a security is credited to the account.", "Ein Ertrag aus einem Wertpapier wird dem Konto gutgeschrieben."],
  "csv_type_ui_19": ["Interest income is credited to the account.", "Zinserträge werden dem Konto gutgeschrieben."],
  "csv_type_ui_20": ["Interest expense is debited from the account.", "Zinsaufwand wird vom Konto abgebucht."],
  "csv_type_ui_21": ["Fees are debited from the account.", "Gebühren werden vom Konto abgebucht."],
  "csv_type_ui_22": ["Previously charged fees are credited back to the account.", "Zuvor berechnete Gebühren werden dem Konto erstattet."],
  "csv_type_ui_23": ["Taxes are debited from the account.", "Steuern werden vom Konto abgebucht."],
  "csv_type_ui_24": ["A tax refund is credited to the account.", "Eine Steuererstattung wird dem Konto gutgeschrieben."],
  "csv_type_ui_25": ["Money moves between your own accounts; the two sides belong to one transfer.", "Geld wird zwischen eigenen Konten umgebucht; beide Seiten gehören zu einem Kontoübertrag."],
  "csv_type_ui_26": ["Securities move between your own portfolios without a purchase or sale.", "Wertpapiere werden zwischen eigenen Depots übertragen, ohne Kauf oder Verkauf."],
  "upload_drop": ["Drop multiple files here or choose files.", "Mehrere Dateien hierher ziehen oder Dateien auswählen."],
  "upload_selected": ["Selected files", "Ausgewählte Dateien"],
  "upload_csv": ["CSV files", "CSV-Dateien"],
  "upload_add": ["Add files", "Dateien hinzufügen"],
  "historicalPricesRefreshing": [
    "Historical prices are updating in the background. The charts will refresh automatically.",
    "Historische Kurse werden im Hintergrund aktualisiert. Die Diagramme aktualisieren sich automatisch."
  ],
  "m0": [
    " YTD",
    " seit Jahresbeginn"
  ],
  "m1": [
    " priority",
    " Priorität"
  ],
  "m2": [
    " targets",
    " Ziele"
  ],
  "m3": [
    " · Ambiguous",
    " · Mehrdeutig"
  ],
  "m4": [
    " — target unavailable",
    " — Ziel nicht verfügbar"
  ],
  "m5": [
    "% of",
    "% von"
  ],
  "m6": [
    "(amounts, dates, fees and taxes unchanged; no automatic transaction deduplication)",
    "(Beträge, Daten, Gebühren und Steuern unverändert; keine automatische Buchungsbereinigung)"
  ],
  "m7": [
    "(nested)",
    "(verschachtelt)"
  ],
  "m8": [
    "(optional)",
    "(optional)"
  ],
  "m9": [
    ") keeps its identity and takes the name, identifiers and feed settings of",
    ") behält seine Identität und übernimmt Namen, Kennungen und Kursquellen von"
  ],
  "m10": [
    "), keep",
    "), behalten"
  ],
  "m11": [
    "). The second entry is removed after its history is transferred.",
    "). Der zweite Eintrag wird nach Übertragung seiner Historie entfernt."
  ],
  "m12": [
    ", row",
    ", Zeile"
  ],
  "m13": [
    ". Error is the root mean square of classification deviations relative to total portfolio value; lower is better.",
    ". Der Fehler ist der quadratische Mittelwert der Klassifizierungsabweichungen relativ zum Gesamtvermögen; kleiner ist besser."
  ],
  "m14": [
    ". Its historical prices will be divided by the same ratio, rounded to the stored price precision. Historical holdings will be expressed in the new share units. Cash amounts stay unchanged.",
    ". Historische Kurse werden durch dasselbe Verhältnis geteilt und auf die gespeicherte Kursgenauigkeit gerundet. Historische Bestände werden in neuen Anteilseinheiten ausgedrückt. Geldbeträge bleiben unverändert."
  ],
  "m15": [
    ". Saving updates all linked bookings together.",
    ". Speichern aktualisiert alle verknüpften Buchungen gemeinsam."
  ],
  "m16": [
    ".bak",
    ".bak"
  ],
  "m17": [
    "1. Add CSV files",
    "1. CSV-Dateien hinzufügen"
  ],
  "m18": [
    "2. Detect transfers",
    "2. Umbuchungen erkennen"
  ],
  "m19": [
    "2. Review import",
    "2. Import prüfen"
  ],
  "m20": [
    "3. Review transfer candidates",
    "3. Mögliche Umbuchungen prüfen"
  ],
  "m21": [
    "An up-to-date analysis of your portfolio data, calculated with Portfolio Performance.",
    "Aktuelle Auswertung deiner Portfoliodaten, berechnet mit Portfolio Performance."
  ],
  "m22": [
    "A database snapshot is saved before merging. This screen has no Undo action. If there was a cash payment or a sale as part of the change, record it separately; merging does not create cash transactions.",
    "Vor dem Zusammenführen wird ein Datenbank-Snapshot gespeichert. Diese Aktion lässt sich hier nicht rückgängig machen. Zugehörige Zahlungen oder Verkäufe bitte separat buchen; beim Zusammenführen entstehen keine Geldbuchungen."
  ],
  "m23": [
    "ACCOUNT",
    "ACCOUNT"
  ],
  "m24": [
    "API error",
    "API-Fehler"
  ],
  "m25": [
    "Absolute performance result",
    "Absolutes Performance-Ergebnis"
  ],
  "m26": [
    "Account",
    "Konto"
  ],
  "m27": [
    "Account / portfolio",
    "Konto / Depot"
  ],
  "m28": [
    "Account balances",
    "Kontostände"
  ],
  "m29": [
    "Account transfer",
    "Kontoumbuchung"
  ],
  "m30": [
    "Accounts",
    "Konten"
  ],
  "m31": [
    "Accumulated performance",
    "Kumulierte Performance"
  ],
  "m32": [
    "Accumulated portfolio performance over time",
    "Kumulierte Portfolioentwicklung im Zeitverlauf"
  ],
  "m33": [
    "Across",
    "Verteilt auf"
  ],
  "m34": [
    "Active",
    "Aktiv"
  ],
  "m35": [
    "Actual",
    "Ist"
  ],
  "m36": [
    "Actual minus target: positive is overweight, negative is underweight. Percentage points use total portfolio value.",
    "Ist minus Soll: positive Werte bedeuten Übergewichtung, negative Untergewichtung. Prozentpunkte beziehen sich auf das Gesamtvermögen."
  ],
  "m37": [
    "Actual value and share of total portfolio value",
    "Ist-Wert und Anteil am Gesamtvermögen"
  ],
  "m38": [
    "Actual versus target",
    "Ist und Soll"
  ],
  "m39": [
    "Actual · total portfolio",
    "Ist · Gesamtportfolio"
  ],
  "m40": [
    "Add CSV files for at least two accounts before matching transfers.",
    "Vor der Umbuchungserkennung CSV-Dateien für mindestens zwei Konten hinzufügen."
  ],
  "m41": [
    "Add file",
    "Datei hinzufügen"
  ],
  "m42": [
    "Add one or more account exports, map columns, and review possible internal transfers before importing.",
    "Kontoexporte hinzufügen, Spalten zuordnen und mögliche interne Umbuchungen vor dem Import prüfen."
  ],
  "m43": [
    "Add target unit",
    "Zieleinheit hinzufügen"
  ],
  "m44": [
    "Add tax / fee / foreign unit",
    "Steuer / Gebühr / Fremdwährung hinzufügen"
  ],
  "m45": [
    "Adjustment",
    "Anpassung"
  ],
  "m46": [
    "After",
    "Nachher"
  ],
  "m47": [
    "All",
    "Alle"
  ],
  "m48": [
    "All ETFs",
    "Alle ETFs"
  ],
  "m49": [
    "All accepted changes are stored in PostgreSQL.",
    "Alle bestätigten Änderungen sind gespeichert."
  ],
  "m50": [
    "All accounts",
    "Alle Konten"
  ],
  "m51": [
    "All economic events in this document, with linked bookings shown once.",
    "Alle Geschäftsvorfälle dieses Portfolios; verknüpfte Buchungen erscheinen einmal."
  ],
  "m52": [
    "All existing securities",
    "Alle vorhandenen Wertpapiere"
  ],
  "m53": [
    "All income",
    "Alle Erträge"
  ],
  "m54": [
    "All investments and cash accounts",
    "Alle Anlagen und Geldkonten"
  ],
  "m55": [
    "All issues",
    "Alle Hinweise"
  ],
  "m56": [
    "All percentages use the portfolio total at the corresponding time. Target percentages can change because of direct assignments or unclassified holdings.",
    "Alle Prozentwerte beziehen sich auf das jeweilige Gesamtvermögen. Direkte Zuordnungen oder nicht klassifizierte Bestände können die Soll-Anteile verändern."
  ],
  "m57": [
    "All portfolios",
    "Alle Depots"
  ],
  "m58": [
    "All returned adjustments are nonnegative (BUY_ONLY_COMPATIBLE). This describes the PP result; it is not a no-selling optimization or a guarantee that the full amount can be allocated.",
    "Alle ermittelten Anpassungen sind nicht negativ (BUY_ONLY_COMPATIBLE). Das beschreibt das PP-Ergebnis, garantiert aber weder eine Optimierung ohne Verkäufe noch die vollständige Verteilung des Betrags."
  ],
  "m59": [
    "All securities",
    "Alle Wertpapiere"
  ],
  "m60": [
    "All types",
    "Alle Typen"
  ],
  "m61": [
    "Allocation",
    "Allokation"
  ],
  "m62": [
    "Allocation effect",
    "Auswirkung auf die Allokation"
  ],
  "m63": [
    "Allocation error:",
    "Allokationsfehler:"
  ],
  "m64": [
    "Allocation history",
    "Allokationsverlauf"
  ],
  "m65": [
    "Allocation notices",
    "Hinweise zur Allokation"
  ],
  "m66": [
    "Ambiguous",
    "Mehrdeutig"
  ],
  "m67": [
    "Ambiguous transfer candidate",
    "Mehrdeutiger Umbuchungskandidat"
  ],
  "m68": [
    "Ambiguous: more than one adjustment distribution can satisfy these constraints. PP shows one solution.",
    "Mehrdeutig: Mehrere Verteilungen erfüllen die Bedingungen. PP zeigt eine mögliche Lösung."
  ],
  "m69": [
    "Amount",
    "Betrag"
  ],
  "m70": [
    "Amount (",
    "Betrag ("
  ],
  "m71": [
    "Amounts",
    "Beträge"
  ],
  "m72": [
    "Amounts and quantities are entered as positive numbers; Portfolio Performance determines their financial effect.",
    "Beträge und Stückzahlen positiv eingeben; Portfolio Performance bestimmt ihre finanzielle Wirkung."
  ],
  "m73": [
    "Amounts use the currency of the booking. Foreign values and exchange rates are optional except for gross value units.",
    "Beträge gelten in der Buchungswährung. Fremdwährungswerte und Wechselkurse sind außer bei Bruttowerteinheiten optional."
  ],
  "m74": [
    "Analysis",
    "Auswertung"
  ],
  "m75": [
    "Analysis scope",
    "Auswertungsumfang"
  ],
  "m76": [
    "Analyze batch",
    "Import analysieren"
  ],
  "m77": [
    "Annual returns",
    "Jahresrenditen"
  ],
  "m78": [
    "Annualized IRR",
    "Annualisierter interner Zinsfuß"
  ],
  "m79": [
    "Annualized TTWROR",
    "Annualisierte TTWROR"
  ],
  "m80": [
    "Apply",
    "Anwenden"
  ],
  "m81": [
    "Apply automatic classifications",
    "Automatische Klassifizierungen übernehmen"
  ],
  "m82": [
    "Apply filters",
    "Filter anwenden"
  ],
  "m83": [
    "Apply mapping",
    "Zuordnung anwenden"
  ],
  "m84": [
    "Asset Class",
    "Anlageklasse"
  ],
  "m85": [
    "Assigned in",
    "Zugeordnet in"
  ],
  "m86": [
    "Assigned investments",
    "Zugeordnete Anlagen"
  ],
  "m87": [
    "Assignment weight",
    "Zuordnungsgewicht"
  ],
  "m88": [
    "Assumed annual return",
    "Angenommene Jahresrendite"
  ],
  "m89": [
    "Attached fees",
    "Zugeordnete Gebühren"
  ],
  "m90": [
    "Attached taxes",
    "Zugeordnete Steuern"
  ],
  "m91": [
    "Authentication is handled securely by Pocket ID. This application never receives or stores your passkey.",
    "Die sichere Anmeldung erfolgt über Pocket ID. Diese Anwendung erhält und speichert deinen Passkey nicht."
  ],
  "m92": [
    "Automatic",
    "Automatisch"
  ],
  "m93": [
    "Automatic classification",
    "Automatische Klassifizierung"
  ],
  "m94": [
    "Automatic classifications",
    "Automatische Klassifizierungen"
  ],
  "m95": [
    "Automatic management could not be restored.",
    "Automatische Verwaltung konnte nicht wiederhergestellt werden."
  ],
  "m96": [
    "Available",
    "Verfügbar"
  ],
  "m97": [
    "Back",
    "Zurück"
  ],
  "m98": [
    "Back to overview",
    "Zurück zur Übersicht"
  ],
  "m99": [
    "Backend unavailable",
    "Server nicht verfügbar"
  ],
  "m100": [
    "Background quotes are updating. This report reloads when the update finishes.",
    "Kurse werden im Hintergrund aktualisiert. Danach wird diese Auswertung neu geladen."
  ],
  "m101": [
    "Balance",
    "Kontostand"
  ],
  "m102": [
    "Base",
    "Basis"
  ],
  "m103": [
    "Base currency",
    "Basiswährung"
  ],
  "m104": [
    "Base currency ·",
    "Basiswährung ·"
  ],
  "m105": [
    "Base-currency value",
    "Wert in Basiswährung"
  ],
  "m106": [
    "Before",
    "Vorher"
  ],
  "m107": [
    "Before deviation:",
    "Abweichung vorher:"
  ],
  "m108": [
    "Benchmark",
    "Benchmark"
  ],
  "m109": [
    "Benchmark comparison ·",
    "Benchmarkvergleich ·"
  ],
  "m110": [
    "Blocked",
    "Blockiert"
  ],
  "m111": [
    "Booked amount",
    "Gebuchter Betrag"
  ],
  "m112": [
    "Booking preview",
    "Buchungsvorschau"
  ],
  "m113": [
    "Breadcrumbs",
    "Pfadnavigation"
  ],
  "m114": [
    "Bring an existing portfolio",
    "Bestehendes Portfolio übernehmen"
  ],
  "m115": [
    "Broad ETFs only",
    "Nur breit gestreute ETFs"
  ],
  "m116": [
    "Broad ETFs only avoids individual stocks and narrow sector/thematic funds.",
    "Breit gestreute ETFs schließen Einzelaktien und enge Branchen- oder Themenfonds aus."
  ],
  "m117": [
    "Buy",
    "Kauf"
  ],
  "m118": [
    "Buys / sells",
    "Käufe / Verkäufe"
  ],
  "m119": [
    "By security / account",
    "Nach Wertpapier / Konto"
  ],
  "m120": [
    "By year",
    "Nach Jahr"
  ],
  "m121": [
    "Amount before fees and taxes",
    "Betrag vor Berücksichtigung von Gebühren und Steuern"
  ],
  "m122": [
    "Actual booked amount (charges already taken into account)",
    "Tatsächlich gebuchter Betrag (Abzüge/Zuschläge bereits berücksichtigt)"
  ],
  "m123": [
    "CSV column",
    "CSV-Spalte"
  ],
  "m124": [
    "CSV file",
    "CSV-Datei"
  ],
  "m125": [
    "CSV import complete",
    "CSV-Import abgeschlossen"
  ],
  "m126": [
    "CSV import profiles",
    "CSV-Importprofile"
  ],
  "m127": [
    "CSV imports and Yahoo quote updates are committed transactionally to PostgreSQL.",
    "CSV-Importe und Kursaktualisierungen werden vollständig gespeichert."
  ],
  "m128": [
    "CSV profiles could not be loaded.",
    "CSV-Profile konnten nicht geladen werden."
  ],
  "m129": [
    "CSV profiles →",
    "CSV-Profile →"
  ],
  "m130": [
    "Calculate preview",
    "Vorschau berechnen"
  ],
  "m131": [
    "Calculating historical performance with Portfolio Performance…",
    "Historische Performance wird mit Portfolio Performance berechnet…"
  ],
  "m132": [
    "Calculating monthly projection…",
    "Monatliche Prognose wird berechnet…"
  ],
  "m133": [
    "Calculating…",
    "Wird berechnet…"
  ],
  "m134": [
    "Calculation notice",
    "Berechnungshinweis"
  ],
  "m135": [
    "Cancel",
    "Abbrechen"
  ],
  "m136": [
    "Cancel import",
    "Import abbrechen"
  ],
  "taxonomy_category_cash": [
    "Cash",
    "Guthaben"
  ],
  "m138": [
    "Cash-flow adjusted",
    "Um Zahlungsflüsse bereinigt"
  ],
  "m139": [
    "Cash-flow detail",
    "Zahlungsflüsse im Detail"
  ],
  "m140": [
    "Category changes",
    "Änderungen je Kategorie"
  ],
  "m141": [
    "Changes performance only",
    "Gilt nur für die Performance"
  ],
  "m142": [
    "Choose",
    "Auswählen"
  ],
  "m143": [
    "Choose a CSV file.",
    "CSV-Datei auswählen."
  ],
  "m144": [
    "Choose a document",
    "Portfolio auswählen"
  ],
  "m145": [
    "Choose a portfolio",
    "Depot auswählen"
  ],
  "m146": [
    "Choose a security",
    "Wertpapier auswählen"
  ],
  "m147": [
    "Choose benchmark",
    "Benchmark auswählen"
  ],
  "m148": [
    "Choose file",
    "Datei auswählen"
  ],
  "m149": [
    "Choose the owning account explicitly. Uploading and analysis do not modify the document.",
    "Das zugehörige Konto ausdrücklich auswählen. Hochladen und Analyse verändern das Portfolio nicht."
  ],
  "m150": [
    "Choose “Opening balance as of” for a non-zero opening balance.",
    "Für einen Anfangsbestand ungleich null „Anfangsbestand zum“ auswählen."
  ],
  "m151": [
    "Classification",
    "Klassifizierung"
  ],
  "m152": [
    "Classification management unavailable",
    "Klassifizierungsverwaltung nicht verfügbar"
  ],
  "m153": [
    "Classification status",
    "Klassifizierungsstatus"
  ],
  "m154": [
    "Classification status:",
    "Klassifizierungsstatus:"
  ],
  "m155": [
    "Classifications update automatically · Official ETF data preferred · market-data fallback",
    "Automatische Aktualisierung · Offizielle ETF-Daten bevorzugt · Marktdaten als Ersatz"
  ],
  "m156": [
    "Classified value",
    "Klassifizierter Wert"
  ],
  "m157": [
    "Column mappings",
    "Spaltenzuordnung"
  ],
  "m158": [
    "Combined holding",
    "Zusammengeführter Bestand"
  ],
  "m159": [
    "Combined objective:",
    "Gemeinsames Ziel:"
  ],
  "m160": [
    "Comma",
    "Komma"
  ],
  "m161": [
    "Comma (,)",
    "Komma (,)"
  ],
  "m162": [
    "Compare deterministic scenarios for contributions, investment growth, and purchasing power.",
    "Vergleiche feste Szenarien für Einzahlungen, Wertentwicklung und Kaufkraft."
  ],
  "m163": [
    "Confidence",
    "Sicherheit"
  ],
  "m164": [
    "Configure a CSV import and choose “Save as import profile”.",
    "CSV-Import konfigurieren und „Als Importprofil speichern“ wählen."
  ],
  "m165": [
    "Configure manually.",
    "Manuell konfigurieren."
  ],
  "m166": [
    "Confirm correction",
    "Korrektur bestätigen"
  ],
  "m167": [
    "Confirm import",
    "Import bestätigen"
  ],
  "m168": [
    "Confirm merge",
    "Zusammenführung bestätigen"
  ],
  "m169": [
    "Confirm selected items",
    "Ausgewählte Einträge bestätigen"
  ],
  "m170": [
    "Confirmation commits the complete import atomically to PostgreSQL.",
    "Die Bestätigung speichert den gesamten Import in einem Schritt."
  ],
  "m171": [
    "Connection lost. Reload the security to check whether the correction completed before trying again.",
    "Verbindung unterbrochen. Wertpapier neu laden und prüfen, ob die Korrektur abgeschlossen wurde, bevor du es erneut versuchst."
  ],
  "m172": [
    "Connection lost. Reload the security to check whether the merge completed before trying again.",
    "Verbindung unterbrochen. Wertpapier neu laden und prüfen, ob die Zusammenführung abgeschlossen wurde, bevor du es erneut versuchst."
  ],
  "m173": [
    "Conservative",
    "Konservativ"
  ],
  "m174": [
    "Consider these targets",
    "Diese Ziele berücksichtigen"
  ],
  "m175": [
    "Context",
    "Kontext"
  ],
  "m176": [
    "Contribution",
    "Beitrag"
  ],
  "m177": [
    "Contributions vs growth",
    "Einzahlungen und Wertzuwachs"
  ],
  "m178": [
    "Converted value",
    "Umgerechneter Wert"
  ],
  "m179": [
    "Correct quantity",
    "Stückzahl korrigieren"
  ],
  "m180": [
    "Corrected quantity",
    "Korrigierte Stückzahl"
  ],
  "m181": [
    "Correction",
    "Korrektur"
  ],
  "m182": [
    "Correction preview",
    "Korrekturvorschau"
  ],
  "m183": [
    "Correlation evidence",
    "Korrelationsgrundlage"
  ],
  "m184": [
    "Cost basis",
    "Einstandswert"
  ],
  "m185": [
    "Could not edit security. Please try again.",
    "Wertpapier konnte nicht bearbeitet werden. Bitte erneut versuchen."
  ],
  "m186": [
    "Could not load performance",
    "Performance konnte nicht geladen werden"
  ],
  "m187": [
    "Could not load security",
    "Wertpapier konnte nicht geladen werden"
  ],
  "m188": [
    "Could not load taxonomies",
    "Klassifizierungen konnten nicht geladen werden"
  ],
  "m189": [
    "Could not load the portfolio",
    "Portfolio konnte nicht geladen werden"
  ],
  "m190": [
    "Could not load transactions",
    "Buchungen konnten nicht geladen werden"
  ],
  "m191": [
    "Could not prepare or complete the correction. Please try again.",
    "Korrektur konnte nicht vorbereitet oder abgeschlossen werden. Bitte erneut versuchen."
  ],
  "m192": [
    "Could not prepare or complete the merge. Please try again.",
    "Zusammenführung konnte nicht vorbereitet oder abgeschlossen werden. Bitte erneut versuchen."
  ],
  "m193": [
    "Country",
    "Land"
  ],
  "m194": [
    "Country and Region overlap geographically, so using both gives geography more influence.",
    "Land und Region überschneiden sich geografisch. Bei gemeinsamer Auswahl erhält die geografische Verteilung mehr Gewicht."
  ],
  "m195": [
    "Create",
    "Erstellen"
  ],
  "m196": [
    "Create account or portfolio in this preview",
    "Konto oder Depot in dieser Vorschau anlegen"
  ],
  "m197": [
    "Create an empty portfolio or import a Portfolio Performance file above.",
    "Leeres Portfolio erstellen oder oben eine Portfolio-Performance-Datei importieren."
  ],
  "m198": [
    "Create an empty portfolio without a file.",
    "Ein leeres Portfolio ohne Datei erstellen."
  ],
  "m199": [
    "Create destination account",
    "Zielkonto erstellen"
  ],
  "m200": [
    "Create for batch",
    "Für diesen Import erstellen"
  ],
  "m201": [
    "Create in preview",
    "In Vorschau erstellen"
  ],
  "m202": [
    "Create investment portfolio",
    "Depot erstellen"
  ],
  "m203": [
    "Create missing account / portfolio",
    "Fehlendes Konto / Depot erstellen"
  ],
  "m204": [
    "Create missing account, portfolio or security",
    "Fehlendes Konto, Depot oder Wertpapier erstellen"
  ],
  "m205": [
    "Create portfolio",
    "Portfolio erstellen"
  ],
  "m206": [
    "Create transfer",
    "Umbuchung erstellen"
  ],
  "m207": [
    "Creates the named record immediately. Add security identifiers through its existing details editor.",
    "Der Eintrag wird sofort erstellt. Wertpapierkennungen lassen sich anschließend in den Details ergänzen."
  ],
  "m208": [
    "Creating…",
    "Wird erstellt…"
  ],
  "m209": [
    "Cumulative TTWROR",
    "Kumulierte TTWROR"
  ],
  "m210": [
    "Currency",
    "Währung"
  ],
  "m211": [
    "Current",
    "Aktuell"
  ],
  "m212": [
    "Current calculated holding",
    "Aktuell berechneter Bestand"
  ],
  "m213": [
    "Current holding value",
    "Aktueller Bestandswert"
  ],
  "m214": [
    "Current portfolio base",
    "Heutiger Portfoliobestand"
  ],
  "m215": [
    "Current positions",
    "Aktuelle Positionen"
  ],
  "m216": [
    "Current quantity",
    "Aktuelle Stückzahl"
  ],
  "m217": [
    "Current quantity:",
    "Aktuelle Stückzahl:"
  ],
  "m218": [
    "Current value",
    "Aktueller Wert"
  ],
  "m219": [
    "Current wealth",
    "Aktuelles Vermögen"
  ],
  "m220": [
    "Current, read-only classification values calculated with Portfolio Performance.",
    "Aktuelle, schreibgeschützte Klassifizierungswerte von Portfolio Performance."
  ],
  "m221": [
    "Custom",
    "Benutzerdefiniert"
  ],
  "m222": [
    "Custom range",
    "Eigener Zeitraum"
  ],
  "m223": [
    "DKB*.csv",
    "DKB*.csv"
  ],
  "m224": [
    "Data",
    "Daten"
  ],
  "m225": [
    "Data quality",
    "Datenqualität"
  ],
  "m226": [
    "Database persistence",
    "Speicherung"
  ],
  "m227": [
    "Database portfolio overview",
    "Portfolioübersicht"
  ],
  "m228": [
    "Database snapshot ·",
    "Bewertungsstand ·"
  ],
  "m229": [
    "Database taxonomies",
    "Klassifizierungen"
  ],
  "m230": [
    "Database taxonomy allocation",
    "Allokation nach Klassifizierung"
  ],
  "m231": [
    "Database transactions",
    "Buchungen"
  ],
  "m232": [
    "Date",
    "Datum"
  ],
  "m233": [
    "Date & time",
    "Datum und Uhrzeit"
  ],
  "m234": [
    "Date tolerance (days)",
    "Datumstoleranz (Tage)"
  ],
  "m235": [
    "Date tolerance must be a whole number from 0 to 31.",
    "Die Datumstoleranz muss eine ganze Zahl von 0 bis 31 sein."
  ],
  "m236": [
    "Decimal",
    "Dezimalzeichen"
  ],
  "m237": [
    "Decimal separator",
    "Dezimaltrennzeichen"
  ],
  "m238": [
    "Decision",
    "Entscheidung"
  ],
  "m239": [
    "Delete",
    "Löschen"
  ],
  "m240": [
    "Delete profile “{{name}}”?",
    "Profil „{{name}}“ löschen?"
  ],
  "m241": [
    "Delete selected",
    "Auswahl löschen"
  ],
  "m242": [
    "Deleting…",
    "Wird gelöscht…"
  ],
  "m243": [
    "Delimiter",
    "Trennzeichen"
  ],
  "m244": [
    "Deposit",
    "Einzahlung"
  ],
  "m245": [
    "Deposits",
    "Einzahlungen"
  ],
  "m246": [
    "Destination",
    "Ziel"
  ],
  "m247": [
    "Details",
    "Details"
  ],
  "m248": [
    "Detection:",
    "Erkennung:"
  ],
  "m249": [
    "Deviation",
    "Abweichung"
  ],
  "m250": [
    "Deviation after",
    "Abweichung nachher"
  ],
  "m251": [
    "Deviation before",
    "Abweichung vorher"
  ],
  "m252": [
    "Deviation is the root mean square of participating category deviations. All percentages use the portfolio total at the corresponding time; PP targets can change with direct assignments or unclassified holdings.",
    "Die Abweichung ist der quadratische Mittelwert der beteiligten Kategorieabweichungen. Prozentwerte beziehen sich auf das jeweilige Gesamtvermögen; direkte Zuordnungen oder nicht klassifizierte Bestände können die PP-Ziele verändern."
  ],
  "m253": [
    "Discard the unsaved quote updates and reload this document from disk?",
    "Ungespeicherte Kursaktualisierungen verwerfen und die Datei neu laden?"
  ],
  "m254": [
    "Dividend",
    "Dividende"
  ],
  "m255": [
    "Dividends",
    "Dividenden"
  ],
  "m256": [
    "Dividends & interest",
    "Dividenden und Zinsen"
  ],
  "m257": [
    "Dividends & interest →",
    "Dividenden und Zinsen →"
  ],
  "m258": [
    "Document",
    "Portfolio"
  ],
  "m259": [
    "Document load error",
    "Fehler beim Laden des Portfolios"
  ],
  "m260": [
    "Document not found",
    "Portfolio nicht gefunden"
  ],
  "m261": [
    "Document reloaded.",
    "Portfolio neu geladen."
  ],
  "m262": [
    "Drawdown",
    "Drawdown"
  ],
  "m263": [
    "Drill-down",
    "Detailansicht"
  ],
  "m264": [
    "Duplicate",
    "Duplikat"
  ],
  "m265": [
    "Economic events",
    "Geschäftsvorfälle"
  ],
  "m266": [
    "Edit",
    "Bearbeiten"
  ],
  "m267": [
    "Edit booking",
    "Buchung bearbeiten"
  ],
  "m268": [
    "Edit security",
    "Wertpapier bearbeiten"
  ],
  "m269": [
    "Edit target weights",
    "Zielgewichte bearbeiten"
  ],
  "m270": [
    "Edit targets",
    "Ziele bearbeiten"
  ],
  "m271": [
    "Eligible instruments",
    "Geeignete Instrumente"
  ],
  "m272": [
    "Encrypted documents cannot be saved by this backend.",
    "Verschlüsselte Dateien können nicht gespeichert werden."
  ],
  "m273": [
    "End value",
    "Endwert"
  ],
  "m274": [
    "Enter",
    "Eingeben"
  ],
  "m275": [
    "Enter a classification and a weight between 0 and 100.",
    "Klassifizierung und Gewicht zwischen 0 und 100 eingeben."
  ],
  "m276": [
    "Enter a non-negative quantity with at most 8 decimal places.",
    "Eine nicht negative Stückzahl mit höchstens 8 Nachkommastellen eingeben."
  ],
  "m277": [
    "Enter a portfolio name and select its reference account.",
    "Depotnamen eingeben und Referenzkonto auswählen."
  ],
  "m278": [
    "Enter a positive investment amount.",
    "Positiven Anlagebetrag eingeben."
  ],
  "m279": [
    "Enter an account name and a three-letter currency.",
    "Kontonamen und dreistelligen Währungscode eingeben."
  ],
  "m280": [
    "Enter an investment amount.",
    "Anlagebetrag eingeben."
  ],
  "m281": [
    "Entire portfolio",
    "Gesamtportfolio"
  ],
  "m282": [
    "Error",
    "Fehler"
  ],
  "m283": [
    "Ex-date",
    "Ex-Tag"
  ],
  "m284": [
    "Exact",
    "Exakt"
  ],
  "m285": [
    "Exact source header",
    "Exakte Quellüberschrift"
  ],
  "m286": [
    "Exchange rate (transaction currency per foreign unit)",
    "Wechselkurs (Buchungswährung je Fremdwährungseinheit)"
  ],
  "m287": [
    "Excluded",
    "Ausgeschlossen"
  ],
  "m288": [
    "Excluded:",
    "Ausgeschlossen:"
  ],
  "m289": [
    "Explicitly exclude this file",
    "Diese Datei ausschließen"
  ],
  "m290": [
    "Export Portfolio Performance file →",
    "Portfolio-Performance-Datei exportieren →"
  ],
  "m291": [
    "Extracted items",
    "Erkannte Einträge"
  ],
  "m292": [
    "Extracting…",
    "Wird ausgelesen…"
  ],
  "m293": [
    "FEE",
    "FEE"
  ],
  "m294": [
    "Fee",
    "Gebühr"
  ],
  "m295": [
    "Fee refund",
    "Gebührenerstattung"
  ],
  "m296": [
    "Fees",
    "Gebühren"
  ],
  "m297": [
    "Fees / taxes",
    "Gebühren / Steuern"
  ],
  "m298": [
    "File / bank",
    "Datei / Bank"
  ],
  "m299": [
    "File / row",
    "Datei / Zeile"
  ],
  "m300": [
    "Filename pattern (optional)",
    "Dateinamensmuster (optional)"
  ],
  "m301": [
    "Files",
    "Dateien"
  ],
  "m302": [
    "Filter or document not found",
    "Filter oder Portfolio nicht gefunden"
  ],
  "m303": [
    "Five-year checkpoints",
    "Fünfjahresschritte"
  ],
  "m304": [
    "For overlapping classifications (",
    "Bei überlappenden Klassifizierungen ("
  ],
  "m305": [
    "For overlapping prices, keep",
    "Bei überlappenden Kursen beibehalten"
  ],
  "m306": [
    "For portfolios, the selected account becomes the reference account. New records are stored only on confirmation.",
    "Bei Depots wird das gewählte Konto zum Referenzkonto. Neue Einträge werden erst bei Bestätigung gespeichert."
  ],
  "m307": [
    "Foreign amount",
    "Fremdwährungsbetrag"
  ],
  "m308": [
    "Foreign currency",
    "Fremdwährung"
  ],
  "m309": [
    "Foreign gross amount",
    "Bruttobetrag in Fremdwährung"
  ],
  "m310": [
    "Foreign gross currency",
    "Bruttowährung"
  ],
  "m311": [
    "Format",
    "Format"
  ],
  "m312": [
    "From",
    "Von"
  ],
  "m313": [
    "Full rebalance",
    "Vollständiges Rebalancing"
  ],
  "m314": [
    "Future contributions",
    "Künftige Einzahlungen"
  ],
  "m315": [
    "GROSS_VALUE",
    "GROSS_VALUE"
  ],
  "m316": [
    "Gross",
    "Brutto"
  ],
  "m317": [
    "Gross value",
    "Bruttowert"
  ],
  "m318": [
    "Hierarchy",
    "Hierarchie"
  ],
  "m319": [
    "High",
    "Hoch"
  ],
  "m320": [
    "High-confidence unique matches are linked on confirmation. Ambiguous candidates remain separate.",
    "Eindeutige Treffer mit hoher Sicherheit werden bei Bestätigung verknüpft. Mehrdeutige Kandidaten bleiben getrennt."
  ],
  "m321": [
    "Historical",
    "Historisch"
  ],
  "m322": [
    "Historical feed",
    "Historische Kursquelle"
  ],
  "m323": [
    "Historical performance",
    "Historische Performance"
  ],
  "m324": [
    "Historical returns",
    "Historische Renditen"
  ],
  "m325": [
    "Historical returns are not a forecast of future returns. Scenarios are deterministic assumptions, not probabilities.",
    "Historische Renditen sind keine Prognose. Szenarien beruhen auf festen Annahmen und stellen keine Wahrscheinlichkeiten dar."
  ],
  "m326": [
    "Historical transactions and prices remain attached to this security. Automatic classification and market-data resolution may refresh using the new identifiers.",
    "Historische Buchungen und Kurse bleiben diesem Wertpapier zugeordnet. Automatische Klassifizierung und Marktdaten können anhand der neuen Kennungen aktualisiert werden."
  ],
  "m327": [
    "History start date",
    "Beginn der Historie"
  ],
  "m328": [
    "Holdings",
    "Bestände"
  ],
  "m329": [
    "IRR",
    "Interner Zinsfuß"
  ],
  "m330": [
    "IRR, annualized",
    "Interner Zinsfuß, annualisiert"
  ],
  "m331": [
    "IRR:",
    "Interner Zinsfuß:"
  ],
  "m332": [
    "ISIN",
    "ISIN"
  ],
  "m333": [
    "Identical exposure profiles are consolidated only when target fit is preserved. All nonzero purchases are shown, including cents. Monetary preview only; no orders or share quantities.",
    "Identische Anlageprofile werden nur bei unveränderter Zielerreichung zusammengefasst. Alle Käufe größer null werden einschließlich Centbeträgen angezeigt. Reine Betragsvorschau ohne Orders oder Stückzahlen."
  ],
  "m334": [
    "Identifiers detected in text",
    "Im Text erkannte Kennungen"
  ],
  "m335": [
    "Ignore",
    "Ignorieren"
  ],
  "m336": [
    "Ignore leading rows",
    "Anfangszeilen überspringen"
  ],
  "m337": [
    "Ignore rows at beginning",
    "Zeilen am Anfang überspringen"
  ],
  "m338": [
    "Ignore rows at beginning must be a whole number of zero or greater.",
    "Übersprungene Anfangszeilen müssen eine ganze Zahl ab null sein."
  ],
  "m339": [
    "Ignore rows at end",
    "Zeilen am Ende überspringen"
  ],
  "m340": [
    "Ignore rows at end must be a whole number of zero or greater.",
    "Übersprungene Endzeilen müssen eine ganze Zahl ab null sein."
  ],
  "m341": [
    "Ignore suggestion",
    "Vorschlag ignorieren"
  ],
  "m342": [
    "Ignore trailing rows",
    "Endzeilen überspringen"
  ],
  "m343": [
    "Import",
    "Importieren"
  ],
  "m344": [
    "Import ",
    "Importieren "
  ],
  "m345": [
    "Import CSV",
    "CSV-Import"
  ],
  "m346": [
    "Import CSV files (internal transfers are detected automatically) →",
    "CSV-Dateien importieren (Umbuchungen werden automatisch erkannt) →"
  ],
  "m347": [
    "Import CSV transactions",
    "CSV-Buchungen importieren"
  ],
  "m348": [
    "Import PDF",
    "PDF-Import"
  ],
  "m349": [
    "Import PDF statements",
    "PDF-Abrechnungen importieren"
  ],
  "m350": [
    "Import PDF statements →",
    "PDF-Abrechnungen importieren →"
  ],
  "m351": [
    "Import PDF →",
    "PDF importieren →"
  ],
  "m352": [
    "Import Portfolio Performance file",
    "Portfolio-Performance-Datei importieren"
  ],
  "m353": [
    "Import file",
    "Datei importieren"
  ],
  "m354": [
    "Import mode",
    "Importmodus"
  ],
  "m355": [
    "Import profile",
    "Importprofil"
  ],
  "m356": [
    "Import separately",
    "Getrennt importieren"
  ],
  "m357": [
    "Imported",
    "Importiert"
  ],
  "m358": [
    "Importing and validating…",
    "Wird importiert und geprüft…"
  ],
  "m359": [
    "Importing…",
    "Wird importiert…"
  ],
  "m360": [
    "Improved",
    "Verbessert"
  ],
  "m361": [
    "Inbound delivery",
    "Einlieferung"
  ],
  "m362": [
    "Income",
    "Erträge"
  ],
  "m363": [
    "Income payments only. Reset filters to show all booking types.",
    "Nur Ertragszahlungen. Filter zurücksetzen, um alle Buchungsarten anzuzeigen."
  ],
  "m364": [
    "Incompatible",
    "Nicht kompatibel"
  ],
  "m365": [
    "Incomplete currency conversion. Totals with missing values are unavailable.",
    "Unvollständige Währungsumrechnung. Summen mit fehlenden Werten sind nicht verfügbar."
  ],
  "m366": [
    "Inexact",
    "Näherung"
  ],
  "m367": [
    "Inexact: PP could not satisfy all target constraints. These adjustments are an approximation.",
    "Näherung: PP konnte nicht alle Zielbedingungen erfüllen. Diese Anpassungen sind eine Annäherung."
  ],
  "m368": [
    "Inflation",
    "Inflation"
  ],
  "m369": [
    "Information",
    "Information"
  ],
  "m370": [
    "Interest",
    "Zinsen"
  ],
  "m371": [
    "Interest charge",
    "Zinsbelastung"
  ],
  "m372": [
    "Interest charges",
    "Zinsbelastungen"
  ],
  "m373": [
    "Internal transfer detected",
    "Interne Umbuchung erkannt"
  ],
  "m374": [
    "Internal transfer detection",
    "Interne Umbuchungen erkennen"
  ],
  "m375": [
    "Invalid classification weight",
    "Ungültiges Klassifizierungsgewicht"
  ],
  "m376": [
    "Invest new money",
    "Neues Geld investieren"
  ],
  "m377": [
    "Invest new money distributes the entered amount across existing eligible investment vehicles to find a weighted compromise across the selected taxonomy targets. It never recommends selling existing positions.",
    "Neues Geld wird auf geeignete bestehende Anlagen verteilt, um einen gewichteten Kompromiss zwischen den gewählten Klassifizierungszielen zu finden. Bestehende Positionen werden nicht zum Verkauf vorgeschlagen."
  ],
  "m378": [
    "Invested value",
    "Investierter Wert"
  ],
  "m379": [
    "Investment",
    "Anlage"
  ],
  "m380": [
    "Investment candidates",
    "Anlagekandidaten"
  ],
  "m381": [
    "Investment gain/loss",
    "Anlagegewinn/-verlust"
  ],
  "m382": [
    "Investment gain/loss:",
    "Anlagegewinn/-verlust:"
  ],
  "m383": [
    "Investment growth",
    "Wertzuwachs"
  ],
  "m384": [
    "Investment portfolio",
    "Depot"
  ],
  "m385": [
    "Investment portfolios",
    "Depots"
  ],
  "m386": [
    "Investment universe",
    "Anlageuniversum"
  ],
  "m387": [
    "Investment vehicle",
    "Anlageinstrument"
  ],
  "m388": [
    "Investments",
    "Anlagen"
  ],
  "m389": [
    "Issue",
    "Hinweis"
  ],
  "m390": [
    "Issue type",
    "Hinweistyp"
  ],
  "m391": [
    "Item",
    "Eintrag"
  ],
  "m392": [
    "Keep current security’s assignments",
    "Zuordnungen des aktuellen Wertpapiers behalten"
  ],
  "m393": [
    "Keep current security’s prices",
    "Kurse des aktuellen Wertpapiers behalten"
  ],
  "m394": [
    "Keep selected security’s assignments",
    "Zuordnungen des ausgewählten Wertpapiers behalten"
  ],
  "m395": [
    "Keep selected security’s prices",
    "Kurse des ausgewählten Wertpapiers behalten"
  ],
  "m396": [
    "Kind",
    "Art"
  ],
  "m397": [
    "Language",
    "Sprache"
  ],
  "m398": [
    "Last known prices",
    "Letzte bekannte Kurse"
  ],
  "m399": [
    "Latest feed",
    "Aktuelle Kursquelle"
  ],
  "m400": [
    "Latest price",
    "Letzter Kurs"
  ],
  "m401": [
    "Leave 1 for a name/ISIN change with unchanged share quantities. Enter a known conversion ratio only if share quantities changed.",
    "Bei Namens-/ISIN-Änderungen ohne Stückzahländerung den Wert 1 belassen. Ein bekanntes Umtauschverhältnis nur bei geänderter Stückzahl eingeben."
  ],
  "m402": [
    "Loaded ·",
    "Geladen ·"
  ],
  "m403": [
    "Loading classification contributions…",
    "Klassifizierungsbeiträge werden geladen…"
  ],
  "m404": [
    "Loading current values…",
    "Aktuelle Werte werden geladen…"
  ],
  "m405": [
    "Loading database records…",
    "Daten werden geladen…"
  ],
  "m406": [
    "Loading portfolio",
    "Portfolio wird geladen"
  ],
  "m407": [
    "Loading portfolios",
    "Portfolios werden geladen"
  ],
  "m408": [
    "Loading profiles…",
    "Profile werden geladen…"
  ],
  "m409": [
    "Loading securities…",
    "Wertpapiere werden geladen…"
  ],
  "m410": [
    "Loading security",
    "Wertpapier wird geladen"
  ],
  "m411": [
    "Loading security classifications…",
    "Wertpapierklassifizierungen werden geladen…"
  ],
  "m412": [
    "Loading taxonomies",
    "Klassifizierungen werden geladen"
  ],
  "m413": [
    "Loading transactions",
    "Buchungen werden geladen"
  ],
  "m414": [
    "Loading…",
    "Wird geladen…"
  ],
  "m415": [
    "Long-term analysis",
    "Langfristige Auswertung"
  ],
  "m416": [
    "Low",
    "Niedrig"
  ],
  "m417": [
    "Manage",
    "Verwalten"
  ],
  "m418": [
    "Management",
    "Verwaltung"
  ],
  "m419": [
    "Manual",
    "Manuell"
  ],
  "m420": [
    "Manual classification",
    "Manuelle Klassifizierung"
  ],
  "m421": [
    "Manual override could not be saved.",
    "Manuelle Zuordnung konnte nicht gespeichert werden."
  ],
  "m422": [
    "Manual weight",
    "Manuelles Gewicht"
  ],
  "m423": [
    "Market value",
    "Marktwert"
  ],
  "m424": [
    "Master data",
    "Stammdaten"
  ],
  "m425": [
    "Matching uses PP transaction semantics, exact amount/currency, different accounts and the configured date window. Buy/sell rows are never transfer candidates.",
    "Die Zuordnung verwendet die PP-Buchungslogik, exakte Beträge und Währungen, unterschiedliche Konten und das gewählte Datumsfenster. Käufe und Verkäufe werden nicht als Umbuchungen behandelt."
  ],
  "m426": [
    "Maximum drawdown",
    "Maximaler Drawdown"
  ],
  "m427": [
    "Maximum drawdown duration",
    "Maximale Drawdown-Dauer"
  ],
  "m428": [
    "Meaning",
    "Bedeutung"
  ],
  "m429": [
    "Meaning of the CSV amount",
    "Bedeutung des CSV-Betrags"
  ],
  "m430": [
    "Medium",
    "Mittel"
  ],
  "m431": [
    "Merge securities",
    "Wertpapiere zusammenführen"
  ],
  "m432": [
    "Merged security executions",
    "Zusammengeführte Wertpapierausführungen"
  ],
  "m433": [
    "Merging…",
    "Wird zusammengeführt…"
  ],
  "m434": [
    "Message",
    "Meldung"
  ],
  "m435": [
    "Missing exchange rate",
    "Fehlender Wechselkurs"
  ],
  "m436": [
    "Missing investment exposures",
    "Fehlende Anlagezuordnungen"
  ],
  "m437": [
    "Missing price",
    "Fehlender Kurs"
  ],
  "m438": [
    "Mode",
    "Modus"
  ],
  "m439": [
    "Money-weighted return that reflects the timing and size of your investments.",
    "Geldgewichtete Rendite, die Zeitpunkt und Höhe deiner Einzahlungen berücksichtigt."
  ],
  "m440": [
    "Month",
    "Monat"
  ],
  "m441": [
    "Monthly income",
    "Monatliche Erträge"
  ],
  "m442": [
    "Monthly investment",
    "Monatliche Einzahlung"
  ],
  "m443": [
    "Monthly investments are scenario inputs only and are added at each month end. No transactions are created.",
    "Monatliche Einzahlungen gelten nur für das Szenario und werden zum Monatsende berücksichtigt. Es entstehen keine Buchungen."
  ],
  "m444": [
    "My portfolios",
    "Meine Portfolios"
  ],
  "m445": [
    "Name",
    "Name"
  ],
  "m446": [
    "Name must not be empty",
    "Name darf nicht leer sein"
  ],
  "m447": [
    "Navigation",
    "Navigation"
  ],
  "m448": [
    "Negative adjustments",
    "Negative Anpassungen"
  ],
  "m449": [
    "Negative holding",
    "Negativer Bestand"
  ],
  "m450": [
    "Net",
    "Netto"
  ],
  "m451": [
    "Net adjustment",
    "Nettoanpassung"
  ],
  "m452": [
    "Net contributions",
    "Nettoeinzahlungen"
  ],
  "m453": [
    "New booking",
    "Neue Buchung"
  ],
  "m454": [
    "New booking →",
    "Neue Buchung →"
  ],
  "m455": [
    "New shares per old share",
    "Neue Anteile je altem Anteil"
  ],
  "m456": [
    "Next →",
    "Weiter →"
  ],
  "m457": [
    "No",
    "Nein"
  ],
  "m458": [
    "No ISIN",
    "Keine ISIN"
  ],
  "m459": [
    "No accounts are available in this portfolio.",
    "In diesem Portfolio sind keine Konten verfügbar."
  ],
  "m460": [
    "No accounts yet.",
    "Noch keine Konten vorhanden."
  ],
  "m461": [
    "No adjustments were returned. Check the taxonomy assignments and rebalancing inclusion settings.",
    "Keine Anpassungen ermittelt. Klassifizierungszuordnungen und Rebalancing-Einstellungen prüfen."
  ],
  "m462": [
    "No current investments contribute to this classification.",
    "Keine aktuellen Anlagen tragen zu dieser Klassifizierung bei."
  ],
  "m463": [
    "No historical data",
    "Keine historischen Daten"
  ],
  "m464": [
    "No historical performance is available.",
    "Keine historische Performance verfügbar."
  ],
  "m465": [
    "No income in this selection.",
    "Keine Erträge in dieser Auswahl."
  ],
  "m466": [
    "No investment portfolios yet.",
    "Noch keine Depots vorhanden."
  ],
  "m467": [
    "No issues in this selection.",
    "Keine Hinweise in dieser Auswahl."
  ],
  "m468": [
    "No matching profile.",
    "Kein passendes Profil."
  ],
  "m469": [
    "No other securities are available in this workspace.",
    "In diesem Portfolio sind keine weiteren Wertpapiere verfügbar."
  ],
  "m470": [
    "No portfolio valuation is available for this reporting period.",
    "Für diesen Berichtszeitraum ist keine Portfoliobewertung verfügbar."
  ],
  "m471": [
    "No portfolios yet",
    "Noch keine Portfolios"
  ],
  "m472": [
    "No possible internal transfers were found. Valid rows can still be imported separately.",
    "Keine möglichen internen Umbuchungen gefunden. Gültige Zeilen können getrennt importiert werden."
  ],
  "m473": [
    "No prices are available for the selected period.",
    "Für den gewählten Zeitraum sind keine Kurse verfügbar."
  ],
  "m474": [
    "No profile / configure manually",
    "Kein Profil / manuell konfigurieren"
  ],
  "m475": [
    "No profile / temporary configuration",
    "Kein Profil / temporäre Konfiguration"
  ],
  "m476": [
    "No profiles yet",
    "Noch keine Profile"
  ],
  "m477": [
    "No purchase proposal could be calculated. Check the messages above and the taxonomy's assignments, targets and inclusion settings.",
    "Kein Kaufvorschlag berechnet. Hinweise sowie Zuordnungen, Ziele und Einbeziehungseinstellungen der Klassifizierung prüfen."
  ],
  "m478": [
    "No securities yet.",
    "Noch keine Wertpapiere vorhanden."
  ],
  "m479": [
    "No security-level performance record is available for the selected period.",
    "Für den gewählten Zeitraum ist keine Wertpapierperformance verfügbar."
  ],
  "m480": [
    "No starting allocation",
    "Keine Ausgangsallokation"
  ],
  "m481": [
    "No target",
    "Kein Ziel"
  ],
  "m482": [
    "No taxonomies",
    "Keine Klassifizierungen"
  ],
  "m483": [
    "No ticker",
    "Kein Ticker"
  ],
  "m484": [
    "No transactions found",
    "Keine Buchungen gefunden"
  ],
  "m485": [
    "No transactions match this filter.",
    "Keine Buchungen entsprechen diesem Filter."
  ],
  "m486": [
    "No unsaved changes were present.",
    "Keine ungespeicherten Änderungen vorhanden."
  ],
  "m487": [
    "Nominal",
    "Nominal"
  ],
  "m488": [
    "None",
    "Keine"
  ],
  "m489": [
    "Normalized transactions (",
    "Normalisierte Buchungen ("
  ],
  "m490": [
    "Not classified",
    "Nicht klassifiziert"
  ],
  "m491": [
    "Not held",
    "Nicht im Bestand"
  ],
  "m492": [
    "Not reached",
    "Nicht erreicht"
  ],
  "m493": [
    "Note",
    "Notiz"
  ],
  "m494": [
    "Observed",
    "Festgestellt"
  ],
  "m495": [
    "Occurrence",
    "Vorkommen"
  ],
  "m496": [
    "On target",
    "Im Ziel"
  ],
  "m497": [
    "One security, one combined history",
    "Ein Wertpapier, eine gemeinsame Historie"
  ],
  "m498": [
    "Open Wealth Projection →",
    "Vermögensprognose öffnen →"
  ],
  "m499": [
    "Open navigation",
    "Navigation öffnen"
  ],
  "m500": [
    "Open portfolio",
    "Portfolio öffnen"
  ],
  "m501": [
    "Open portfolio overview →",
    "Portfolioübersicht öffnen →"
  ],
  "m502": [
    "Open taxonomy allocation →",
    "Allokation öffnen →"
  ],
  "m503": [
    "Open transaction history →",
    "Buchungsverlauf öffnen →"
  ],
  "m504": [
    "Opening balance (optional)",
    "Anfangsbestand (optional)"
  ],
  "m505": [
    "Opening balance as of",
    "Anfangsbestand zum"
  ],
  "m506": [
    "Opening balances",
    "Anfangsbestände"
  ],
  "m507": [
    "Optimized",
    "Optimiert"
  ],
  "m508": [
    "Original details",
    "Originaldetails"
  ],
  "m509": [
    "Original net",
    "Ursprünglicher Nettobetrag"
  ],
  "m510": [
    "Outbound delivery",
    "Auslieferung"
  ],
  "m511": [
    "Outdated price",
    "Veralteter Kurs"
  ],
  "m512": [
    "Overview",
    "Übersicht"
  ],
  "m513": [
    "Overweight",
    "Übergewichtet"
  ],
  "m514": [
    "Owner",
    "Zugehöriges Konto"
  ],
  "m515": [
    "PDF files",
    "PDF-Dateien"
  ],
  "m516": [
    "PORTFOLIO",
    "PORTFOLIO"
  ],
  "m517": [
    "PP field",
    "PP-Feld"
  ],
  "m518": [
    "PP interval: reference date excluded, end date included",
    "PP-Zeitraum: Referenzdatum ausgeschlossen, Enddatum eingeschlossen"
  ],
  "m519": [
    "PP result requires reductions",
    "PP-Ergebnis erfordert Reduzierungen"
  ],
  "m520": [
    "PP target field",
    "PP-Zielfeld"
  ],
  "m521": [
    "PP valuation ·",
    "PP-Bewertung ·"
  ],
  "m522": [
    "Page",
    "Seite"
  ],
  "m523": [
    "Password (encrypted files only)",
    "Passwort (nur verschlüsselte Dateien)"
  ],
  "m524": [
    "Password required",
    "Passwort erforderlich"
  ],
  "m525": [
    "Payments",
    "Zahlungen"
  ],
  "m526": [
    "Percentages use total portfolio value. Deviation is actual minus target: positive means overweight, negative means underweight. Percentage differences are shown in percentage points (pp).",
    "Prozentwerte beziehen sich auf das Gesamtvermögen. Abweichung ist Ist minus Soll: positiv bedeutet Übergewichtung, negativ Untergewichtung. Prozentuale Differenzen erscheinen in Prozentpunkten (PP)."
  ],
  "m527": [
    "Performance",
    "Performance"
  ],
  "m528": [
    "Permanently delete this transaction? This cannot be undone.",
    "Diese Buchung endgültig löschen? Dies lässt sich nicht rückgängig machen."
  ],
  "m529": [
    "Permanently delete {{count}} transactions? This cannot be undone.",
    "{{count}} Buchungen endgültig löschen? Dies lässt sich nicht rückgängig machen."
  ],
  "m530": [
    "Point (.)",
    "Punkt (.)"
  ],
  "m531": [
    "Portfolio",
    "Portfolio"
  ],
  "m532": [
    "Portfolio (for buys/sells)",
    "Depot (für Käufe/Verkäufe)"
  ],
  "m533": [
    "vibefolium",
    "vibefolium"
  ],
  "m534": [
    "Portfolio Performance calculation",
    "Portfolio-Performance-Berechnung"
  ],
  "m535": [
    "Portfolio Performance reference",
    "Portfolio-Performance-Referenz"
  ],
  "m536": [
    "Portfolio Performance-style rebalancing preview",
    "Rebalancing-Vorschau nach Portfolio Performance"
  ],
  "m537": [
    "Portfolio and benchmark returns",
    "Portfolio- und Benchmarkrenditen"
  ],
  "m538": [
    "Portfolio details & export →",
    "Stammdaten und Export →"
  ],
  "m539": [
    "Portfolio drawdown",
    "Portfolio-Drawdown"
  ],
  "m540": [
    "Portfolio imported successfully",
    "Portfolio erfolgreich importiert"
  ],
  "m541": [
    "Portfolio list unavailable",
    "Portfolioliste nicht verfügbar"
  ],
  "m542": [
    "Portfolio name (optional)",
    "Portfolioname (optional)"
  ],
  "m543": [
    "Portfolio overview",
    "Portfolioübersicht"
  ],
  "m544": [
    "Portfolio performance excluding net external contributions.",
    "Portfolioentwicklung ohne externe Nettoeinzahlungen."
  ],
  "m545": [
    "Portfolio return independent of the timing and size of external cash flows.",
    "Portfoliorendite unabhängig von Zeitpunkt und Höhe externer Zahlungsflüsse."
  ],
  "m546": [
    "Portfolio summary",
    "Portfoliozusammenfassung"
  ],
  "m547": [
    "Portfolio transfer",
    "Depotübertrag"
  ],
  "m548": [
    "Portfolio used for performance analysis",
    "Depot für die Performance-Auswertung"
  ],
  "m549": [
    "Portfolio value",
    "Portfoliowert"
  ],
  "m550": [
    "Portfolio value over time",
    "Portfoliowert im Zeitverlauf"
  ],
  "m551": [
    "Portfolio workspaces",
    "Meine Portfolios"
  ],
  "m552": [
    "Portfolios",
    "Depots"
  ],
  "m553": [
    "Portfolios unavailable",
    "Portfolios nicht verfügbar"
  ],
  "m554": [
    "Positive adjustments",
    "Positive Anpassungen"
  ],
  "m555": [
    "Positive adjustments add or invest money; negative adjustments reduce, sell, or withdraw. These are monetary adjustments, not executable orders.",
    "Positive Anpassungen führen Geld zu oder investieren; negative reduzieren, verkaufen oder entnehmen. Dies sind Betragsanpassungen, keine ausführbaren Orders."
  ],
  "m556": [
    "Possible profiles:",
    "Mögliche Profile:"
  ],
  "m557": [
    "Preparing…",
    "Wird vorbereitet…"
  ],
  "m558": [
    "Preview booking",
    "Buchung prüfen"
  ],
  "m559": [
    "Preview correction",
    "Korrektur prüfen"
  ],
  "m560": [
    "Preview expires",
    "Vorschau gültig bis"
  ],
  "m561": [
    "Previewing…",
    "Vorschau wird erstellt…"
  ],
  "m562": [
    "Price",
    "Kurs"
  ],
  "m563": [
    "Price date",
    "Kursdatum"
  ],
  "m564": [
    "Price history",
    "Kursverlauf"
  ],
  "m565": [
    "Prices current",
    "Kurse aktuell"
  ],
  "m566": [
    "Prices updating",
    "Kurse werden aktualisiert"
  ],
  "m567": [
    "Primary",
    "Primär"
  ],
  "m568": [
    "Primary scenario",
    "Hauptszenario"
  ],
  "m569": [
    "Primary scenario summary",
    "Zusammenfassung des Hauptszenarios"
  ],
  "m570": [
    "Priority",
    "Priorität"
  ],
  "m571": [
    "Profile",
    "Profil"
  ],
  "m572": [
    "Profile name",
    "Profilname"
  ],
  "m573": [
    "Profile “{{name}}” deleted.",
    "Profil „{{name}}“ gelöscht."
  ],
  "m574": [
    "Profile “{{name}}” saved.",
    "Profil „{{name}}“ gespeichert."
  ],
  "m575": [
    "Profiles are application configuration. They never change PP account properties and are not stored in the portfolio file.",
    "Profile sind Anwendungseinstellungen. Sie ändern keine PP-Kontoeigenschaften und werden nicht in der Portfoliodatei gespeichert."
  ],
  "m576": [
    "Projected holding",
    "Prognostizierter Bestand"
  ],
  "m577": [
    "Projected investment growth",
    "Prognostizierter Wertzuwachs"
  ],
  "m578": [
    "Projected portfolio value",
    "Prognostizierter Portfoliowert"
  ],
  "m579": [
    "Projected wealth",
    "Prognostiziertes Vermögen"
  ],
  "m580": [
    "Projected wealth by scenario",
    "Prognostiziertes Vermögen nach Szenario"
  ],
  "m581": [
    "Projected wealth in {{years}} years",
    "Prognostiziertes Vermögen nach {{years}} Jahren"
  ],
  "m582": [
    "Projection assumptions",
    "Prognoseannahmen"
  ],
  "m583": [
    "Projection detail",
    "Prognosedetails"
  ],
  "m584": [
    "Projection horizon",
    "Prognosehorizont"
  ],
  "m585": [
    "Projection unavailable",
    "Prognose nicht verfügbar"
  ],
  "m586": [
    "Proposals could not be applied.",
    "Vorschläge konnten nicht übernommen werden."
  ],
  "m587": [
    "Proposed:",
    "Vorgeschlagen:"
  ],
  "m588": [
    "Provider coverage:",
    "Anbieterabdeckung:"
  ],
  "m589": [
    "Provider unavailable",
    "Anbieter nicht verfügbar"
  ],
  "m590": [
    "Purchase",
    "Kauf"
  ],
  "m591": [
    "Purchases",
    "Käufe"
  ],
  "m592": [
    "Quantity corrected. The transaction identity, date, amount and source remain unchanged.",
    "Stückzahl korrigiert. Identität, Datum, Betrag und Quelle der Buchung bleiben erhalten."
  ],
  "m593": [
    "Quote refreshes run through the existing overview and background service. Reload this report to see completed updates.",
    "Kursaktualisierungen erfolgen über die Übersicht im Hintergrund. Diese Auswertung neu laden, um abgeschlossene Aktualisierungen zu sehen."
  ],
  "m594": [
    "Rate",
    "Kurs"
  ],
  "m595": [
    "Reached",
    "Erreicht"
  ],
  "m596": [
    "Reaching the configured target with this amount would also require reductions in some positions.",
    "Um das konfigurierte Ziel mit diesem Betrag zu erreichen, müssten einige Positionen reduziert werden."
  ],
  "m597": [
    "Reading holdings, performance, and transactions…",
    "Bestände, Performance und Buchungen werden geladen…"
  ],
  "m598": [
    "Reading the current overview from the backend…",
    "Aktuelle Übersicht wird geladen…"
  ],
  "m599": [
    "Ready",
    "Bereit"
  ],
  "m600": [
    "Realized gains",
    "Realisierte Gewinne"
  ],
  "m601": [
    "Reason",
    "Grund"
  ],
  "m602": [
    "Reasons",
    "Gründe"
  ],
  "m603": [
    "Rebalance",
    "Rebalancing"
  ],
  "m604": [
    "Recommended purchases",
    "Empfohlene Käufe"
  ],
  "m605": [
    "Record",
    "Eintrag"
  ],
  "m606": [
    "Reference account",
    "Referenzkonto"
  ],
  "m607": [
    "Reference account ·",
    "Referenzkonto ·"
  ],
  "m608": [
    "Region",
    "Region"
  ],
  "m609": [
    "Reload from disk",
    "Datei neu laden"
  ],
  "m610": [
    "Reload report",
    "Auswertung neu laden"
  ],
  "m611": [
    "Reload targets (discard draft)",
    "Ziele neu laden (Entwurf verwerfen)"
  ],
  "m612": [
    "Reload the taxonomy to obtain its current revision.",
    "Klassifizierung neu laden, um die aktuelle Version zu erhalten."
  ],
  "m613": [
    "Reloading…",
    "Wird neu geladen…"
  ],
  "m614": [
    "Remove",
    "Entfernen"
  ],
  "m615": [
    "Remove unit",
    "Einheit entfernen"
  ],
  "m616": [
    "Reporting period",
    "Berichtszeitraum"
  ],
  "m617": [
    "Requested investment",
    "Gewünschte Anlage"
  ],
  "m618": [
    "Reset",
    "Zurücksetzen"
  ],
  "m619": [
    "Residual",
    "Restbetrag"
  ],
  "m620": [
    "Residual (requested − net)",
    "Restbetrag (gewünscht − netto)"
  ],
  "m621": [
    "Retired",
    "Stillgelegt"
  ],
  "m622": [
    "Reusable parsing and mapping configuration for this portfolio document.",
    "Wiederverwendbare Einstellungen für Dateiformat und Spaltenzuordnung dieses Portfolios."
  ],
  "m623": [
    "Review",
    "Prüfen"
  ],
  "m624": [
    "Review data quality →",
    "Datenqualität prüfen →"
  ],
  "m625": [
    "Review merge",
    "Zusammenführung prüfen"
  ],
  "m626": [
    "Review merge with existing security",
    "Zusammenführung mit vorhandenem Wertpapier prüfen"
  ],
  "m627": [
    "Review recorded data and follow the appropriate correction workflow. No quotes are fetched by this report.",
    "Gespeicherte Daten prüfen und passende Korrektur öffnen. Diese Auswertung ruft keine Kurse ab."
  ],
  "m628": [
    "Review →",
    "Prüfen →"
  ],
  "m629": [
    "Revision",
    "Version"
  ],
  "m630": [
    "Row",
    "Zeile"
  ],
  "m631": [
    "SECURITY",
    "SECURITY"
  ],
  "m632": [
    "Samples",
    "Beispiele"
  ],
  "m633": [
    "Save",
    "Speichern"
  ],
  "m634": [
    "Save as profile",
    "Als Profil speichern"
  ],
  "m635": [
    "Save booking",
    "Buchung speichern"
  ],
  "m636": [
    "Save changes",
    "Änderungen speichern"
  ],
  "m637": [
    "Save conflict: the file changed on disk. Reload it before trying again.",
    "Speicherkonflikt: Die Datei wurde geändert. Vor einem erneuten Versuch neu laden."
  ],
  "m638": [
    "Save profile",
    "Profil speichern"
  ],
  "m639": [
    "Saved on disk",
    "Gespeichert"
  ],
  "m640": [
    "Saving replaces the source file only after validation and keeps one",
    "Speichern ersetzt die Quelldatei erst nach Prüfung und behält eine"
  ],
  "m641": [
    "Saving…",
    "Wird gespeichert…"
  ],
  "m642": [
    "Scenario comparison",
    "Szenariovergleich"
  ],
  "m643": [
    "Scenarios",
    "Szenarien"
  ],
  "m644": [
    "Secondary owners for extracted transfers",
    "Weitere Konten für erkannte Umbuchungen"
  ],
  "m645": [
    "Sector",
    "Branche"
  ],
  "m646": [
    "Securities",
    "Wertpapiere"
  ],
  "m647": [
    "Securities merged. The combined history is now attached to this security.",
    "Wertpapiere zusammengeführt. Die gemeinsame Historie ist nun diesem Wertpapier zugeordnet."
  ],
  "m648": [
    "Security",
    "Wertpapier"
  ],
  "m649": [
    "Security / account",
    "Wertpapier / Konto"
  ],
  "m650": [
    "Security / description",
    "Wertpapier / Beschreibung"
  ],
  "m651": [
    "Security classifications could not be loaded.",
    "Wertpapierklassifizierungen konnten nicht geladen werden."
  ],
  "m652": [
    "Security details",
    "Wertpapierdetails"
  ],
  "m653": [
    "Security metadata",
    "Wertpapierstammdaten"
  ],
  "m654": [
    "Security not found",
    "Wertpapier nicht gefunden"
  ],
  "m655": [
    "Security price history",
    "Wertpapierkursverlauf"
  ],
  "m656": [
    "Security saved.",
    "Wertpapier gespeichert."
  ],
  "m657": [
    "Security saved. Historical transactions and prices remain attached. Automatic classification and market-data resolution may refresh using the new identifiers.",
    "Wertpapier gespeichert. Historische Buchungen und Kurse bleiben erhalten. Automatische Klassifizierungen und Marktdaten können anhand der neuen Kennungen aktualisiert werden."
  ],
  "m658": [
    "Security with the new identifiers",
    "Wertpapier mit den neuen Kennungen"
  ],
  "m659": [
    "Select ",
    "Auswählen: "
  ],
  "m660": [
    "Select a classification or allocation bar to inspect its investments.",
    "Eine Klassifizierung oder einen Allokationsbalken auswählen, um die Anlagen zu sehen."
  ],
  "m661": [
    "Select a row for investments",
    "Zeile für Anlagen auswählen"
  ],
  "m662": [
    "Select account…",
    "Konto auswählen…"
  ],
  "m663": [
    "Select all visible transactions",
    "Alle sichtbaren Buchungen auswählen"
  ],
  "m664": [
    "Select at least one scenario.",
    "Mindestens ein Szenario auswählen."
  ],
  "m665": [
    "Select at least one taxonomy.",
    "Mindestens eine Klassifizierung auswählen."
  ],
  "m666": [
    "Select the correct security…",
    "Richtiges Wertpapier auswählen…"
  ],
  "m667": [
    "Select the existing entry with the new identifiers. Its transactions and prices will be combined with this security.",
    "Den vorhandenen Eintrag mit den neuen Kennungen auswählen. Seine Buchungen und Kurse werden mit diesem Wertpapier zusammengeführt."
  ],
  "m668": [
    "Selected",
    "Ausgewählt"
  ],
  "m669": [
    "Selected automatically",
    "Automatisch ausgewählt"
  ],
  "m670": [
    "Select…",
    "Auswählen…"
  ],
  "m671": [
    "Sell",
    "Verkauf"
  ],
  "m672": [
    "Semicolon",
    "Semikolon"
  ],
  "m673": [
    "Set manual",
    "Manuell festlegen"
  ],
  "m674": [
    "Shares",
    "Stückzahl"
  ],
  "m675": [
    "Shares — awaiting a matching execution row",
    "Stückzahl — passende Ausführungszeile ausstehend"
  ],
  "m676": [
    "Sign in",
    "Anmelden"
  ],
  "m677": [
    "Sign in with Pocket ID",
    "Mit Pocket ID anmelden"
  ],
  "m678": [
    "Sign out",
    "Abmelden"
  ],
  "m679": [
    "Signed in as",
    "Angemeldet als"
  ],
  "m680": [
    "Single-file import: internal transfers matched against existing transactions are linked on confirmation.",
    "Einzeldatei-Import: Interne Umbuchungen mit passender vorhandener Buchung werden bei Bestätigung verknüpft."
  ],
  "m681": [
    "Skip to content",
    "Zum Inhalt springen"
  ],
  "m682": [
    "Some prices missing",
    "Einige Kurse fehlen"
  ],
  "m683": [
    "Some target exposures cannot be addressed with the currently available",
    "Einige Zielzuordnungen können mit den aktuell verfügbaren Anlagen nicht erreicht werden:"
  ],
  "m684": [
    "Source",
    "Quelle"
  ],
  "m685": [
    "Source account",
    "Quellkonto"
  ],
  "m686": [
    "Source coverage:",
    "Quellabdeckung:"
  ],
  "m687": [
    "Source portfolio",
    "Quelldepot"
  ],
  "m688": [
    "Stable ID:",
    "Stabile ID:"
  ],
  "m689": [
    "Start from scratch",
    "Neu beginnen"
  ],
  "m690": [
    "Start value",
    "Anfangswert"
  ],
  "m691": [
    "Starting a temporary import batch…",
    "Temporärer Import wird gestartet…"
  ],
  "m692": [
    "Status",
    "Status"
  ],
  "m693": [
    "Stored prices",
    "Gespeicherte Kurse"
  ],
  "m694": [
    "Suggested",
    "Vorgeschlagen"
  ],
  "m695": [
    "TAX",
    "TAX"
  ],
  "m696": [
    "TTWROR",
    "TTWROR"
  ],
  "m697": [
    "TTWROR is not annualized until one year of history is available.",
    "TTWROR wird erst ab einem Jahr Historie annualisiert."
  ],
  "m698": [
    "TTWROR ratio",
    "TTWROR-Verhältnis"
  ],
  "m699": [
    "TTWROR:",
    "TTWROR:"
  ],
  "m700": [
    "Tab",
    "Tabulator"
  ],
  "m701": [
    "Target",
    "Soll"
  ],
  "m702": [
    "Target account",
    "Zielkonto"
  ],
  "m703": [
    "Target after",
    "Soll nachher"
  ],
  "m704": [
    "Target amount",
    "Zielbetrag"
  ],
  "m705": [
    "Target before",
    "Soll vorher"
  ],
  "m706": [
    "Target booking units",
    "Zielbuchungseinheiten"
  ],
  "m707": [
    "Target for ",
    "Ziel für "
  ],
  "m708": [
    "Target impact",
    "Zielauswirkung"
  ],
  "m709": [
    "Target portfolio",
    "Zieldepot"
  ],
  "m710": [
    "Target value and share of total portfolio value",
    "Soll-Wert und Anteil am Gesamtvermögen"
  ],
  "m711": [
    "Target · relative to parent",
    "Soll · relativ zur übergeordneten Kategorie"
  ],
  "m712": [
    "Targets are relative to each parent’s distributable target, after direct assignments. Actual percentages use total portfolio value. These weights do not change investment assignments.",
    "Ziele beziehen sich auf das verteilbare Ziel der übergeordneten Kategorie nach direkten Zuordnungen. Ist-Anteile beziehen sich auf das Gesamtvermögen. Diese Gewichte ändern keine Anlagezuordnungen."
  ],
  "m713": [
    "Targets could not be saved.",
    "Ziele konnten nicht gespeichert werden."
  ],
  "m714": [
    "Tax",
    "Steuer"
  ],
  "m715": [
    "Tax refund",
    "Steuererstattung"
  ],
  "m716": [
    "Taxes",
    "Steuern"
  ],
  "m717": [
    "Taxes, fees & foreign amounts",
    "Steuern, Gebühren und Fremdwährung"
  ],
  "m718": [
    "Taxonomies",
    "Klassifizierungen"
  ],
  "m719": [
    "Taxonomy",
    "Klassifizierung"
  ],
  "m720": [
    "Taxonomy allocation",
    "Allokation nach Klassifizierung"
  ],
  "m721": [
    "Taxonomy not found",
    "Klassifizierung nicht gefunden"
  ],
  "m722": [
    "Text-based statements supported by the installed Portfolio Performance importers. Scans without text require a different source file.",
    "Textbasierte Abrechnungen, die von den installierten Portfolio-Performance-Importern unterstützt werden. Für Scans ohne Text wird eine andere Quelldatei benötigt."
  ],
  "m723": [
    "The CSV amount excludes fees and taxes. Charges are imported as separate transactions.",
    "Der CSV-Betrag enthält keine Gebühren und Steuern. Diese werden als separate Buchungen importiert."
  ],
  "m724": [
    "The CSV batch could not be cancelled.",
    "CSV-Import konnte nicht abgebrochen werden."
  ],
  "m725": [
    "The CSV batch could not be imported.",
    "CSV-Import konnte nicht übernommen werden."
  ],
  "m726": [
    "The CSV batch could not be started.",
    "CSV-Import konnte nicht gestartet werden."
  ],
  "m727": [
    "The CSV file could not be analyzed.",
    "CSV-Datei konnte nicht analysiert werden."
  ],
  "m728": [
    "The CSV file could not be removed.",
    "CSV-Datei konnte nicht entfernt werden."
  ],
  "m729": [
    "The CSV mapping could not be validated.",
    "CSV-Zuordnung konnte nicht geprüft werden."
  ],
  "m730": [
    "The vibefolium backend could not be reached.",
    "Der Server von vibefolium ist nicht erreichbar."
  ],
  "m731": [
    "The vibefolium backend could not be reached. Make sure it is running on port 8080.",
    "Der Server von vibefolium ist nicht erreichbar. Bitte prüfen, ob er auf Port 8080 läuft."
  ],
  "m732": [
    "The Portfolio Performance import failed.",
    "Portfolio-Performance-Import fehlgeschlagen."
  ],
  "m733": [
    "The account could not be created for this batch.",
    "Konto konnte für diesen Import nicht erstellt werden."
  ],
  "m734": [
    "The backend could not be reached.",
    "Server nicht erreichbar."
  ],
  "m735": [
    "The batch could not be analyzed.",
    "Import konnte nicht analysiert werden."
  ],
  "m736": [
    "The classification details could not be loaded.",
    "Klassifizierungsdetails konnten nicht geladen werden."
  ],
  "m737": [
    "The configured targets are not fully reached with this investment amount and the eligible vehicles. This proposal spends the full budget without reducing existing positions.",
    "Mit diesem Betrag und den geeigneten Anlagen werden die Ziele nicht vollständig erreicht. Der Vorschlag verteilt das gesamte Budget, ohne bestehende Positionen zu reduzieren."
  ],
  "m738": [
    "The current document or selected filters contain no matching economic events.",
    "Das aktuelle Portfolio oder die gewählten Filter enthalten keine passenden Geschäftsvorfälle."
  ],
  "m739": [
    "The displayed automatic taxonomy is selected initially. Add other configured targets when you want a joint optimization.",
    "Die angezeigte automatische Klassifizierung ist vorausgewählt. Für eine gemeinsame Optimierung weitere konfigurierte Ziele hinzufügen."
  ],
  "m740": [
    "The imported transaction keeps its amount without charges; fees and taxes are booked separately.",
    "Die importierte Buchung behält ihren Betrag ohne Abzüge; Gebühren und Steuern werden separat gebucht."
  ],
  "m741": [
    "The merge uses the existing entry’s metadata. Unsaved edits in this form will not be applied.",
    "Die Zusammenführung verwendet die Stammdaten des vorhandenen Eintrags. Ungespeicherte Änderungen in diesem Formular werden nicht übernommen."
  ],
  "m742": [
    "The net adjustment differs from the requested amount. PP's rounding or constraints can leave a residual; it has not been redistributed.",
    "Die Nettoanpassung weicht vom gewünschten Betrag ab. Durch PP-Rundung oder Bedingungen kann ein Restbetrag bleiben; er wurde nicht umverteilt."
  ],
  "m743": [
    "The performance API could not be reached.",
    "Performance-API nicht erreichbar."
  ],
  "m744": [
    "The portfolio backend could not be reached.",
    "Portfolio-Server nicht erreichbar."
  ],
  "m745": [
    "The portfolio could not be created for this batch.",
    "Depot konnte für diesen Import nicht erstellt werden."
  ],
  "m746": [
    "The portfolio could not be created.",
    "Portfolio konnte nicht erstellt werden."
  ],
  "m747": [
    "The profile could not be deleted.",
    "Profil konnte nicht gelöscht werden."
  ],
  "m748": [
    "The profile could not be saved.",
    "Profil konnte nicht gespeichert werden."
  ],
  "m749": [
    "The profile could not be updated.",
    "Profil konnte nicht aktualisiert werden."
  ],
  "m750": [
    "The profile is incompatible with this CSV file.",
    "Das Profil passt nicht zu dieser CSV-Datei."
  ],
  "m751": [
    "The projected holding becomes zero; this position will be closed.",
    "Der prognostizierte Bestand wird null; die Position wird geschlossen."
  ],
  "m752": [
    "The rebalancing preview could not be calculated.",
    "Rebalancing-Vorschau konnte nicht berechnet werden."
  ],
  "m753": [
    "The requested Portfolio Performance document is not available.",
    "Das angeforderte Portfolio ist nicht verfügbar."
  ],
  "m754": [
    "The requested document or taxonomy is not available.",
    "Das angeforderte Portfolio oder die Klassifizierung ist nicht verfügbar."
  ],
  "m755": [
    "The saved target no longer exists. Select a replacement and save; the profile was not silently retargeted.",
    "Das gespeicherte Ziel existiert nicht mehr. Ersatz auswählen und speichern; das Profil wurde nicht automatisch geändert."
  ],
  "m756": [
    "The selected Portfolio Performance document could not be loaded.",
    "Das ausgewählte Portfolio konnte nicht geladen werden."
  ],
  "m757": [
    "The selected document or filter value is not available.",
    "Das gewählte Portfolio oder der Filterwert ist nicht verfügbar."
  ],
  "m758": [
    "The selected transactions could not be deleted.",
    "Die ausgewählten Buchungen konnten nicht gelöscht werden."
  ],
  "m759": [
    "The start date must not be after the end date.",
    "Das Anfangsdatum darf nicht nach dem Enddatum liegen."
  ],
  "m760": [
    "The taxonomy API request failed.",
    "Anfrage der Klassifizierungen fehlgeschlagen."
  ],
  "m761": [
    "The transaction API request failed.",
    "Buchungsanfrage fehlgeschlagen."
  ],
  "m762": [
    "The transfer decision could not be applied.",
    "Umbuchungsentscheidung konnte nicht übernommen werden."
  ],
  "m763": [
    "The uploaded artifact is validated, imported into PostgreSQL and then discarded.",
    "Die hochgeladene Datei wird geprüft, importiert und anschließend verworfen."
  ],
  "m764": [
    "The wealth projection could not be calculated.",
    "Vermögensprognose konnte nicht berechnet werden."
  ],
  "Projection settings could not be loaded.": ["Projection settings could not be loaded.", "Die Einstellungen der Vermögensprognose konnten nicht geladen werden."],
  "Projection settings could not be saved.": ["Projection settings could not be saved.", "Die Einstellungen der Vermögensprognose konnten nicht gespeichert werden."],
  "m765": [
    "The workspace changed. Cancel and reopen Edit security to load current values, then try again.",
    "Das Portfolio wurde geändert. Bearbeitung abbrechen und erneut öffnen, um aktuelle Werte zu laden."
  ],
  "m766": [
    "The workspace changed. Review the correction again before confirming.",
    "Das Portfolio wurde geändert. Korrektur vor der Bestätigung erneut prüfen."
  ],
  "m767": [
    "The workspace changed. Review the merge again before confirming.",
    "Das Portfolio wurde geändert. Zusammenführung vor der Bestätigung erneut prüfen."
  ],
  "m768": [
    "The workspace changed. Your targets were not saved. Reload targets and review your changes before saving again.",
    "Das Portfolio wurde geändert. Die Ziele wurden nicht gespeichert. Ziele neu laden und Änderungen vor dem Speichern prüfen."
  ],
  "m769": [
    "There are no current non-zero holdings.",
    "Derzeit sind keine Bestände größer null vorhanden."
  ],
  "m770": [
    "This Portfolio Performance document is encrypted.",
    "Diese Portfolio-Performance-Datei ist verschlüsselt."
  ],
  "m771": [
    "This amount is new external cashflow. Existing account cash is already included in the current allocation. Preview only; no portfolio changes are made.",
    "Dieser Betrag ist ein neuer externer Zahlungsfluss. Vorhandene Guthaben sind bereits in der aktuellen Allokation enthalten. Nur Vorschau; das Portfolio wird nicht verändert."
  ],
  "m772": [
    "This changes the quantity of an existing historical transaction. The transaction identity, date, amount and source remain unchanged.",
    "Dies ändert die Stückzahl einer bestehenden historischen Buchung. Identität, Datum, Betrag und Quelle bleiben erhalten."
  ],
  "m773": [
    "This database workspace could not be loaded.",
    "Dieses Portfolio konnte nicht geladen werden."
  ],
  "m774": [
    "This document does not define any classifications.",
    "Dieses Portfolio enthält keine Klassifizierungen."
  ],
  "m775": [
    "This investment improves the allocation. Some target deviations remain in this proposal.",
    "Diese Anlage verbessert die Allokation. Einige Zielabweichungen bleiben bestehen."
  ],
  "m776": [
    "This proposal is a weighted compromise. An individual taxonomy may worsen while the combined target fit improves.",
    "Dieser Vorschlag ist ein gewichteter Kompromiss. Einzelne Klassifizierungen können sich verschlechtern, während sich die gemeinsame Zielerreichung verbessert."
  ],
  "m777": [
    "This proposal reaches the active configured targets within one cent per classification.",
    "Dieser Vorschlag erreicht die aktiven Ziele bis auf einen Cent je Klassifizierung."
  ],
  "m778": [
    "This security does not exist in an accessible workspace.",
    "Dieses Wertpapier existiert in keinem zugänglichen Portfolio."
  ],
  "m779": [
    "This security is not currently held. Historical transactions remain available below.",
    "Dieses Wertpapier wird derzeit nicht gehalten. Historische Buchungen sind unten verfügbar."
  ],
  "m780": [
    "This webapp optimization uses Portfolio Performance valuations and taxonomy targets.",
    "Diese Optimierung verwendet Bewertungen und Klassifizierungsziele von Portfolio Performance."
  ],
  "m781": [
    "Ticker",
    "Ticker"
  ],
  "m782": [
    "To",
    "Bis"
  ],
  "m783": [
    "Today",
    "Heute"
  ],
  "m784": [
    "Today's money",
    "Heutige Kaufkraft"
  ],
  "m785": [
    "Top level",
    "Oberste Ebene"
  ],
  "m786": [
    "Total",
    "Gesamt"
  ],
  "m787": [
    "Total allocated",
    "Insgesamt zugeteilt"
  ],
  "m788": [
    "Total cash",
    "Gesamtes Guthaben"
  ],
  "m789": [
    "Total portfolio value",
    "Gesamtvermögen"
  ],
  "m790": [
    "Total · all",
    "Gesamt · alle"
  ],
  "m791": [
    "Trade Republic format detected",
    "Trade-Republic-Format erkannt"
  ],
  "m792": [
    "Transaction currency",
    "Buchungswährung"
  ],
  "m793": [
    "Transaction date",
    "Buchungsdatum"
  ],
  "m794": [
    "Transaction deleted.",
    "Buchung gelöscht."
  ],
  "m795": [
    "Transaction filter",
    "Buchungsfilter"
  ],
  "m796": [
    "Transaction filters",
    "Buchungsfilter"
  ],
  "m797": [
    "Transaction history",
    "Buchungsverlauf"
  ],
  "m798": [
    "Transaction type mapping",
    "Buchungsartenzuordnung"
  ],
  "m799": [
    "Transactions",
    "Buchungen"
  ],
  "m800": [
    "Transactions (combined)",
    "Buchungen (zusammengeführt)"
  ],
  "m801": [
    "Transactions to transfer",
    "Zu übertragende Buchungen"
  ],
  "m802": [
    "Transfer in",
    "Umbuchungseingang"
  ],
  "m803": [
    "Transfer out",
    "Umbuchungsausgang"
  ],
  "m804": [
    "Try again",
    "Erneut versuchen"
  ],
  "m805": [
    "Type",
    "Typ"
  ],
  "m806": [
    "Type mappings",
    "Typzuordnung"
  ],
  "m807": [
    "Unable to complete booking.",
    "Buchung konnte nicht abgeschlossen werden."
  ],
  "m808": [
    "Unable to load",
    "Laden fehlgeschlagen"
  ],
  "m809": [
    "Unable to load benchmark securities.",
    "Benchmark-Wertpapiere konnten nicht geladen werden."
  ],
  "m810": [
    "Unable to load filters.",
    "Filter konnten nicht geladen werden."
  ],
  "m811": [
    "Unable to load income.",
    "Erträge konnten nicht geladen werden."
  ],
  "m812": [
    "Unable to load report.",
    "Auswertung konnte nicht geladen werden."
  ],
  "m813": [
    "Unable to process PDF import.",
    "PDF-Import konnte nicht verarbeitet werden."
  ],
  "m814": [
    "Unassigned value",
    "Nicht zugeordneter Wert"
  ],
  "m815": [
    "Unavailable",
    "Nicht verfügbar"
  ],
  "m816": [
    "Unchanged",
    "Unverändert"
  ],
  "m817": [
    "Unclassified exposure is excluded from the target base",
    "Nicht klassifizierte Anlagen sind aus der Zielbasis ausgeschlossen"
  ],
  "m818": [
    "Unclassified holdings after investment:",
    "Nicht klassifizierte Bestände nach Anlage:"
  ],
  "m819": [
    "Unclassified investments",
    "Nicht klassifizierte Anlagen"
  ],
  "m820": [
    "Unclassified share",
    "Nicht klassifizierter Anteil"
  ],
  "m821": [
    "Underweight",
    "Untergewichtet"
  ],
  "m822": [
    "Unit",
    "Einheit"
  ],
  "m823": [
    "Unrealized gains",
    "Nicht realisierte Gewinne"
  ],
  "m824": [
    "Unsaved changes discarded and document reloaded.",
    "Ungespeicherte Änderungen verworfen und Portfolio neu geladen."
  ],
  "m825": [
    "Update preview",
    "Vorschau aktualisieren"
  ],
  "m826": [
    "Update profile explicitly",
    "Profil ausdrücklich aktualisieren"
  ],
  "m827": [
    "Update the preview before confirming your changed selection.",
    "Vor Bestätigung der geänderten Auswahl die Vorschau aktualisieren."
  ],
  "m828": [
    "Upload & preview",
    "Hochladen und prüfen"
  ],
  "m829": [
    "Use automatic classification",
    "Automatische Klassifizierung verwenden"
  ],
  "m830": [
    "Use zero for a net-zero rebalance or a negative amount for a withdrawal.",
    "Null für eine saldoneutrale Umschichtung oder einen negativen Betrag für eine Entnahme eingeben."
  ],
  "m831": [
    "Validation",
    "Prüfung"
  ],
  "m832": [
    "Valuation date:",
    "Bewertungsdatum:"
  ],
  "m833": [
    "Valuation notice:",
    "Bewertungshinweis:"
  ],
  "m834": [
    "Value",
    "Wert"
  ],
  "m835": [
    "Value in today's money",
    "Wert in heutiger Kaufkraft"
  ],
  "m836": [
    "View taxonomies →",
    "Klassifizierungen anzeigen →"
  ],
  "m837": [
    "View transactions",
    "Buchungen anzeigen"
  ],
  "m838": [
    "View transactions →",
    "Buchungen anzeigen →"
  ],
  "m839": [
    "Volatility (PP reporting-period measure)",
    "Volatilität (PP-Berichtszeitraum)"
  ],
  "m840": [
    "WKN",
    "WKN"
  ],
  "m841": [
    "Warning",
    "Warnung"
  ],
  "m842": [
    "Wealth Projection",
    "Vermögensprognose"
  ],
  "m843": [
    "Wealth Projection →",
    "Vermögensprognose →"
  ],
  "m844": [
    "Wealth composition over time",
    "Vermögenszusammensetzung im Zeitverlauf"
  ],
  "m845": [
    "Wealth milestones",
    "Vermögensmeilensteine"
  ],
  "m846": [
    "What-if assumptions",
    "Szenarioannahmen"
  ],
  "m847": [
    "When classifications overlap",
    "Bei überlappenden Klassifizierungen"
  ],
  "m848": [
    "When prices overlap",
    "Bei überlappenden Kursen"
  ],
  "m849": [
    "Will create security",
    "Wertpapier wird erstellt"
  ],
  "m850": [
    "Withdrawal",
    "Entnahme"
  ],
  "m851": [
    "Withdrawals",
    "Entnahmen"
  ],
  "taxonomy_category_unassigned": [
    "Without classification",
    "Ohne Klassifizierung"
  ],
  "m853": [
    "Working…",
    "Wird verarbeitet…"
  ],
  "m854": [
    "Workspaces →",
    "Meine Portfolios →"
  ],
  "m855": [
    "Worsened",
    "Verschlechtert"
  ],
  "m856": [
    "YTD",
    "Lfd. Jahr"
  ],
  "m857": [
    "Year",
    "Jahr"
  ],
  "m858": [
    "Yes",
    "Ja"
  ],
  "m859": [
    "Your portfolios are stored in PostgreSQL. Portfolio Performance files are used only for import and export.",
    "Deine Portfolios werden zentral gespeichert. Portfolio-Performance-Dateien dienen dem Import und Export."
  ],
  "m860": [
    "Your portfolios could not be loaded.",
    "Deine Portfolios konnten nicht geladen werden."
  ],
  "m861": [
    "Zero quantity",
    "Stückzahl null"
  ],
  "m862": [
    "accounts",
    "Konten"
  ],
  "m863": [
    "accounts ·",
    "Konten ·"
  ],
  "m864": [
    "after. Improvement:",
    "nachher. Verbesserung:"
  ],
  "m865": [
    "are not supported yet.",
    "werden noch nicht unterstützt."
  ],
  "m866": [
    "as of",
    "zum"
  ],
  "m867": [
    "assignments, including any manual assignments. The other assignments in those taxonomies are removed.",
    "Zuordnungen einschließlich manueller Zuordnungen. Die anderen Zuordnungen dieser Klassifizierungen werden entfernt."
  ],
  "m868": [
    "backup.",
    "Sicherungskopie."
  ],
  "m869": [
    "before →",
    "vorher →"
  ],
  "m870": [
    "broad ETFs",
    "breit gestreute ETFs"
  ],
  "m871": [
    "columns · delimiter",
    "Spalten · Trennzeichen"
  ],
  "m872": [
    "conflicting security properties will use the selected security’s values.",
    "bei widersprüchlichen Wertpapiereigenschaften gelten die Werte des ausgewählten Wertpapiers."
  ],
  "m873": [
    "current /",
    "aktuell /"
  ],
  "m874": [
    "data rows =",
    "Datenzeilen ="
  ],
  "m875": [
    "days (",
    "Tage ("
  ],
  "m876": [
    "detected automatically",
    "automatisch erkannt"
  ],
  "m877": [
    "detected ✓",
    "erkannt ✓"
  ],
  "m878": [
    "duplicates",
    "Duplikate"
  ],
  "m879": [
    "duplicates +",
    "Duplikate +"
  ],
  "m880": [
    "economic events",
    "Geschäftsvorfälle"
  ],
  "m881": [
    "eligible instruments",
    "geeignete Instrumente"
  ],
  "m882": [
    "existing transaction rows of the current security will have their share quantities multiplied by",
    "bestehende Buchungszeilen des aktuellen Wertpapiers erhalten Stückzahlen multipliziert mit"
  ],
  "m883": [
    "failed",
    "fehlgeschlagen"
  ],
  "m884": [
    "from",
    "von"
  ],
  "m885": [
    "held securities ·",
    "Wertpapiere im Bestand ·"
  ],
  "m886": [
    "ignored +",
    "ignoriert +"
  ],
  "m887": [
    "imported +",
    "importiert +"
  ],
  "m888": [
    "issues · observed",
    "Hinweise · festgestellt"
  ],
  "m889": [
    "linked as transfer +",
    "als Umbuchung verknüpft +"
  ],
  "m890": [
    "matches",
    "Treffer"
  ],
  "m891": [
    "nodes",
    "Knoten"
  ],
  "m892": [
    "non-zero",
    "ungleich null"
  ],
  "m893": [
    "not updated",
    "nicht aktualisiert"
  ],
  "m894": [
    "of",
    "von"
  ],
  "m895": [
    "of total",
    "des Gesamtwerts"
  ],
  "m896": [
    "overlapping dates/types",
    "überlappende Daten/Typen"
  ],
  "m897": [
    "payments",
    "Zahlungen"
  ],
  "m898": [
    "portfolios",
    "Depots"
  ],
  "m899": [
    "portfolios ·",
    "Depots ·"
  ],
  "m900": [
    "prices.",
    "Kurse."
  ],
  "m901": [
    "priority",
    "Priorität"
  ],
  "m902": [
    "records;",
    "Einträge;"
  ],
  "m903": [
    "relative).",
    "relativ)."
  ],
  "m904": [
    "relative). Lower is better.",
    "relativ). Kleiner ist besser."
  ],
  "m905": [
    "row",
    "Zeile"
  ],
  "m906": [
    "rows · Encoding",
    "Zeilen · Kodierung"
  ],
  "m907": [
    "scenario",
    "Szenario"
  ],
  "m908": [
    "securities ·",
    "Wertpapiere ·"
  ],
  "m909": [
    "selected",
    "ausgewählt"
  ],
  "m910": [
    "shares",
    "Anteile"
  ],
  "m911": [
    "target.",
    "Soll."
  ],
  "m912": [
    "taxonomies",
    "Klassifizierungen"
  ],
  "m913": [
    "the current security’s",
    "des aktuellen Wertpapiers"
  ],
  "m914": [
    "the selected security’s",
    "des ausgewählten Wertpapiers"
  ],
  "m915": [
    "this transaction",
    "diese Buchung"
  ],
  "m916": [
    "total",
    "gesamt"
  ],
  "m917": [
    "transfers",
    "Umbuchungen"
  ],
  "m918": [
    "unresolved.",
    "ungeklärt."
  ],
  "m919": [
    "without classification",
    "ohne Klassifizierung"
  ],
  "m920": [
    "y",
    "J."
  ],
  "m921": [
    "years",
    "Jahren"
  ],
  "m922": [
    "{{count}} transactions deleted.",
    "{{count}} Buchungen gelöscht."
  ],
  "m923": [
    "· Current total:",
    "· Aktueller Gesamtwert:"
  ],
  "m924": [
    "· Improvement:",
    "· Verbesserung:"
  ],
  "m925": [
    "· Mapped fields:",
    "· Zugeordnete Felder:"
  ],
  "m926": [
    "· Matched with existing transaction from",
    "· Zugeordnet zu vorhandener Buchung vom"
  ],
  "m927": [
    "· PostgreSQL",
    "· Gespeichert"
  ],
  "m928": [
    "· Skip end:",
    "· Endzeilen überspringen:"
  ],
  "m929": [
    "· Skip rows:",
    "· Zeilen überspringen:"
  ],
  "m930": [
    "· Target:",
    "· Soll:"
  ],
  "m931": [
    "· applied automatically ·",
    "· automatisch angewendet ·"
  ],
  "m932": [
    "· price from",
    "· Kurs vom"
  ],
  "m933": [
    "· revision",
    "· Version"
  ],
  "m934": [
    "· root (fixed)",
    "· Wurzel (fest)"
  ],
  "m935": [
    "· row",
    "· Zeile"
  ],
  "m936": [
    "· shortened to common available history",
    "· auf gemeinsam verfügbare Historie verkürzt"
  ],
  "m937": [
    "· show price status",
    "· Kursstatus anzeigen"
  ],
  "m938": [
    "· skip",
    "· überspringen"
  ],
  "m939": [
    "· skip end",
    "· Endzeilen überspringen"
  ],
  "m940": [
    "← Overview",
    "← Übersicht"
  ],
  "m941": [
    "← Portfolio",
    "← Portfolio"
  ],
  "m942": [
    "← Portfolio overview",
    "← Portfolioübersicht"
  ],
  "m943": [
    "← Previous",
    "← Zurück"
  ],
  "m944": [
    "← Workspaces",
    "← Meine Portfolios"
  ],
  "m945": [
    "→ After deviation:",
    "→ Abweichung nachher:"
  ],
  "m946": [
    "→ one BUY · Shares",
    "→ ein Kauf · Stückzahl"
  ],
  "m947": [
    "● Unsaved changes",
    "● Ungespeicherte Änderungen"
  ],
  "period_1M": [
    "1M",
    "1 M"
  ],
  "period_3M": [
    "3M",
    "3 M"
  ],
  "period_6M": [
    "6M",
    "6 M"
  ],
  "period_1Y": [
    "1Y",
    "1 J"
  ],
  "period_3Y": [
    "3Y",
    "3 J"
  ],
  "period_5Y": [
    "5Y",
    "5 J"
  ],
  "period_MAX": [
    "MAX",
    "Gesamt"
  ],
  "request_failed": [
    "The request could not be completed.",
    "Die Anfrage konnte nicht abgeschlossen werden."
  ],
  "pdf_imported": [
    "{{count}} items imported. Workspace revision {{version}}.",
    "{{count}} Einträge importiert. Portfolioversion {{version}}."
  ],
  "invalid_target": [
    "{{name}}: enter a target from 0 to 100% with at most two decimal places.",
    "{{name}}: Ziel von 0 bis 100 % mit höchstens zwei Nachkommastellen eingeben."
  ],
  "excess_target": [
    "Targets under {{name}} exceed 100%.",
    "Ziele unter {{name}} überschreiten 100 %."
  ],
  "incomplete_target": [
    "{{name}}: child targets total {{total}}%. PP expects 100%; this incomplete state can be saved without normalization.",
    "{{name}}: Untergeordnete Ziele ergeben {{total}} %. PP erwartet 100 %; dieser unvollständige Zustand kann ohne Normalisierung gespeichert werden."
  ],
  "account_menu": [
    "Account menu",
    "Kontomenü"
  ],
  "history_loading": [
    "Loading annual returns…",
    "Jahresrenditen werden geladen…"
  ],
  "history_error": [
    "Could not load annual returns",
    "Jahresrenditen konnten nicht geladen werden"
  ],
  "performance_revision_changed": [
    "Portfolio data changed during calculation. Please try again.",
    "Die Portfoliodaten wurden während der Berechnung geändert. Bitte erneut versuchen."
  ],
  "p2_1": ["Discard unsaved changes?", "Ungespeicherte Änderungen verwerfen?"],
  "p2_2": ["Filter options could not be loaded.", "Filteroptionen konnten nicht geladen werden."],
  "p2_3": ["Record created.", "Datensatz angelegt."],
  "p2_4": ["Unable to create record.", "Datensatz konnte nicht angelegt werden."],
  "p2_5": ["Create an empty portfolio or import a Portfolio Performance file below.", "Erstelle ein leeres Portfolio oder importiere unten eine Portfolio-Performance-Datei."],
  "p2_6": ["Import progress", "Importfortschritt"],
  "p2_7": ["1. Choose files", "1. Dateien wählen"],
  "p2_8": ["2. Review", "2. Prüfen"],
  "p2_9": ["3. Confirm", "3. Bestätigen"],
  "p2_10": ["Import details", "Importdetails"],
  "p2_11": ["Choose files, then create missing accounts or portfolios within the preview.", "Wähle Dateien und lege fehlende Konten oder Depots direkt in der Vorschau an."],
  "p2_12": ["Review the selected items before confirming.", "Prüfe die ausgewählten Einträge vor dem Bestätigen."],
  "p2_15": ["Skipped", "Übersprungen"],
  "p3_normalized": ["Normalized transactions", "Normalisierte Buchungen"],
  "p3_transfer_review": ["Review transfer candidates", "Umbuchungskandidaten prüfen"],
  "login_oidc": ["Sign in with Pocket ID", "Mit Pocket ID anmelden"],
  "login_status_error": ["Sign-in status could not be loaded.", "Der Anmeldestatus konnte nicht geladen werden."],
  "access_suspended": ["Access suspended", "Zugang gesperrt"],
  "access_contact": ["Contact your Pocket ID administrator to request access.", "Wende dich für den Zugang an deinen Pocket-ID-Administrator."],
  "access_check": ["Check access again", "Zugang erneut prüfen"],
  "csv_format": ["CSV format", "CSV-Format"],
  "csv_embedded_charges": ["Fees and taxes from the same CSV row stay on the transaction.", "Gebühren und Steuern aus derselben CSV-Zeile bleiben an der Buchung."],
  "portfolio_empty_start": ["Start with an empty portfolio or open an existing Portfolio Performance file.", "Lege ein leeres Portfolio an oder importiere eine vorhandene Portfolio-Performance-Datei."],
  "portfolio_search": ["Search portfolios", "Portfolios suchen"],
  "portfolio_search_empty": ["No matching portfolios", "Keine passenden Portfolios"],
  "portfolio_search_clear": ["Clear search", "Suche zurücksetzen"],
  "portfolio_more_actions": ["Actions for {{name}}", "Aktionen für {{name}}"],
  "portfolio_name_required": ["Enter a portfolio name.", "Gib einen Portfolionamen ein."],
  "portfolio_input_formats": ["Portfolio Performance file (.portfolio, .xml, .zip)", "Portfolio-Performance-Datei (.portfolio, .xml, .zip)"],
  "portfolio_import_options": ["Optional import settings", "Optionale Importeinstellungen"],
  "portfolio_close": ["Close", "Schließen"],
  "overview_get_started": ["Get your portfolio started", "Dein Portfolio einrichten"],
  "overview_start_hint": ["Set up an account for manual bookings, or import transactions from a file.", "Richte ein Konto für manuelle Buchungen ein oder importiere Buchungen aus einer Datei."],
  "overview_setup_accounts": ["Set up accounts", "Konten einrichten"],
  "overview_actions": ["Portfolio actions", "Portfolioaktionen"],
  "overview_performance_scope": ["Performance scope", "Performance berechnen für"],
  "mobile_menu": ["Menu", "Menü"],
  "dropzone_choose_files": ["Drag files here or choose them below.", "Ziehe Dateien hierher oder wähle sie unten aus."],
  "csv_import_review_hint": ["Check the destination and preview for each file before confirming.", "Prüfe vor der Bestätigung das Ziel und die Vorschau jeder Datei."],
  "import_create_preview": ["Create preview", "Vorschau erstellen"],
  "import_settings": ["Import settings", "Importeinstellungen"],
  "import_local": ["Import without AI", "Ohne KI importieren"],
  "import_destination": ["Choose a destination", "Ziel auswählen"],
  "import_review": ["Review import", "Import prüfen"],
  "import_transfers_settings": ["Transfer settings", "Einstellungen für Umbuchungen"],
  "import_transfers_preview": ["Create a preview to review bookings and possible transfers.", "Erstelle eine Vorschau, um Buchungen und mögliche Umbuchungen zu prüfen."],
  "import_documents": ["Documents and assignments", "Dokumente und Zuordnungen"],
  "import_source_details": ["Source details", "Quelldaten"],
  "import_proposed_bookings": ["Proposed bookings", "Vorgeschlagene Buchungen"],
  "import_recipient_confirmation": ["Confirm the recipient before sending the excerpts and portfolio details.", "Bestätige den Empfänger, bevor Auszüge und Portfolioangaben gesendet werden."],
  "import_complete": ["Import complete", "Import abgeschlossen"],
  "import_more": ["Import more files", "Weitere Dateien importieren"],
  "import_items_saved": ["{{count}} items imported.", "{{count}} Einträge importiert."],
  "import_changes_saved": ["{{count}} changes saved.", "Gespeicherte Änderungen: {{count}}"],
  "reconcile_with_ai": ["Reconcile with AI", "Mit KI abgleichen"],
  "reconcile_without_ai": ["Reconcile without AI", "Ohne KI abgleichen"],
  "csv_confirm_blocked": ["Resolve the issues in the preview to continue.", "Behebe die Probleme in der Vorschau, um fortzufahren."]
};

export const messageKeys: Record<string, string> = Object.fromEntries(
  Object.entries(messages).map(([key, [english]]) => [english, key]),
);
export const catalogs: Record<'de' | 'en', Record<string, string>> = {
  en: Object.fromEntries(Object.entries(messages).map(([key, [english]]) => [key, english])),
  de: Object.fromEntries(Object.entries(messages).map(([key, [, german]]) => [key, german])),
};
