package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class ClassificationNormalization
{
    static final int VERSION = 2;
    static final String REGION_MAPPING_VERSION = "default-region-mapping-v1"; //$NON-NLS-1$
    private static final BigDecimal ONE_HUNDRED = new BigDecimal("100"); //$NON-NLS-1$
    private static final BigDecimal ROUNDING_TOLERANCE = new BigDecimal("0.5"); //$NON-NLS-1$

    record Normalized(Map<AutomaticTaxonomy, Map<String, Integer>> assignments,
                    Map<AutomaticTaxonomy, List<String>> warnings)
    {
        List<String> warnings(AutomaticTaxonomy taxonomy)
        {
            return warnings.getOrDefault(taxonomy, List.of());
        }
    }

    Normalized normalize(ClassificationSnapshot snapshot)
    {
        Map<AutomaticTaxonomy, Map<String, Integer>> answer = new LinkedHashMap<>();
        Map<AutomaticTaxonomy, List<String>> warnings = new LinkedHashMap<>();
        String assetClass = assetClass(snapshot.assetClass());
        if (assetClass != null)
            answer.put(AutomaticTaxonomy.ASSET_CLASS, Map.of(assetClass, name.abuchen.portfolio.model.Classification.ONE_HUNDRED_PERCENT));

        java.util.ArrayList<String> countryWarnings = new java.util.ArrayList<>();
        Map<String, BigDecimal> countries = normalizeValues(snapshot.countryWeights(), this::country, countryWarnings, "country"); //$NON-NLS-1$
        if (!countries.isEmpty())
        {
            Map<String, Integer> countryAssignments = scaled(countries, countryWarnings, "Country");
            answer.put(AutomaticTaxonomy.COUNTRY, countryAssignments);
            Map<String, Integer> regions = new LinkedHashMap<>();
            // Aggregate the effective country weights once. A second independent
            // normalization/rounding of raw data can create a different total.
            countryAssignments.forEach((country, weight) -> regions.merge(region(country), weight, Math::addExact));
            java.util.ArrayList<String> regionWarnings = new java.util.ArrayList<>();
            answer.put(AutomaticTaxonomy.REGION, Map.copyOf(regions));
            if (regions.values().stream().mapToInt(Integer::intValue).sum() < 10000)
                regionWarnings.add("Region retains the unclassified Country remainder"); //$NON-NLS-1$
            warnings.put(AutomaticTaxonomy.COUNTRY, List.copyOf(countryWarnings));
            warnings.put(AutomaticTaxonomy.REGION, List.copyOf(regionWarnings));
        }

        java.util.ArrayList<String> sectorWarnings = new java.util.ArrayList<>();
        Map<String, BigDecimal> sectors = normalizeValues(snapshot.sectorWeights(), this::sector, sectorWarnings, "sector"); //$NON-NLS-1$
        if (!sectors.isEmpty())
        {
            answer.put(AutomaticTaxonomy.SECTOR, scaled(sectors, sectorWarnings, "Sector")); //$NON-NLS-1$
            warnings.put(AutomaticTaxonomy.SECTOR, List.copyOf(sectorWarnings));
        }
        return new Normalized(Map.copyOf(answer), Map.copyOf(warnings));
    }

    private Map<String, BigDecimal> normalizeValues(Map<String, BigDecimal> values,
                    java.util.function.Function<String, String> normalizer, List<String> warnings, String dimension)
    {
        if (values.values().stream().anyMatch(weight -> weight != null && weight.signum() < 0))
            throw new IllegalArgumentException(dimension + " provider weights contain negative values");
        BigDecimal total = values.values().stream().filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.compareTo(ONE_HUNDRED.add(ROUNDING_TOLERANCE)) > 0)
            throw new IllegalArgumentException(dimension + " provider weights total " + total.toPlainString()
                            + "%; rejected because they materially exceed 100%");
        Map<String, BigDecimal> answer = new LinkedHashMap<>();
        values.forEach((raw, weight) -> {
            if (weight == null || weight.signum() <= 0)
                return;
            String value = normalizer.apply(raw);
            if (value == null)
                warnings.add("Unknown " + dimension + " label left unclassified: " + safe(raw)); //$NON-NLS-1$ //$NON-NLS-2$
            else
                answer.merge(value, weight, BigDecimal::add);
        });
        return answer;
    }

    private Map<String, Integer> scaled(Map<String, BigDecimal> values, List<String> warnings, String dimension)
    {
        BigDecimal total = values.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean normalizeRounding = total.subtract(ONE_HUNDRED).abs().compareTo(ROUNDING_TOLERANCE) <= 0;
        BigDecimal factor = normalizeRounding && total.signum() > 0 ? ONE_HUNDRED.divide(total, 12, RoundingMode.HALF_UP)
                        : BigDecimal.ONE;
        Map<String, Integer> answer = new LinkedHashMap<>();
        values.forEach((name, weight) -> {
            int scaled = weight.multiply(factor).movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValue();
            if (scaled > 0)
                answer.put(name, scaled);
        });
        int scaledTotal = answer.values().stream().mapToInt(Integer::intValue).sum();
        int maximum = name.abuchen.portfolio.model.Classification.ONE_HUNDRED_PERCENT;
        if (normalizeRounding && !answer.isEmpty() && scaledTotal != maximum)
        {
            String largest = answer.entrySet().stream().max(Map.Entry.<String, Integer>comparingByValue().thenComparing(Map.Entry::getKey)).orElseThrow().getKey();
            answer.put(largest, answer.get(largest) + maximum - scaledTotal);
        }
        else if (scaledTotal > maximum)
        {
            throw new IllegalArgumentException(dimension + " assignment weights exceed 100% after rounding");
        }
        else if (scaledTotal < maximum)
            warnings.add(dimension + " leaves " + BigDecimal.valueOf(maximum - scaledTotal).movePointLeft(2) //$NON-NLS-1$
                            + "% unclassified"); //$NON-NLS-1$
        return Map.copyOf(answer);
    }

    String country(String raw)
    {
        String value = key(raw);
        if (value.length() == 2 && Set.of(Locale.getISOCountries()).contains(value.toUpperCase(Locale.ROOT)))
            value = key(new Locale.Builder().setRegion(value.toUpperCase(Locale.ROOT)).build().getDisplayCountry(Locale.ENGLISH));
        if (value.equals("other")) return "Other"; //$NON-NLS-1$ //$NON-NLS-2$
        if (value.isEmpty() || value.contains("cash") || value.equals("unknown")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            return null;
        String normalized = switch (value)
        {
            case "us", "usa", "united states of america", "united states" -> "United States"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            case "hong kong sar china", "hong kong" -> "Hong Kong";
            case "macao sar china", "macao", "macau" -> "Macau";
            case "czech republic", "czechia" -> "Czechia";
            case "uk", "great britain", "united kingdom" -> "United Kingdom"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "korea south", "south korea", "republic of korea", "korea" -> "South Korea"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "russian federation", "russia" -> "Russia"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "turkiye", "turkey" -> "Turkey"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "korea republic of" -> "South Korea"; //$NON-NLS-1$ //$NON-NLS-2$
            case "iran islamic republic of" -> "Iran"; //$NON-NLS-1$ //$NON-NLS-2$
            case "bolivia plurinational state of" -> "Bolivia"; //$NON-NLS-1$ //$NON-NLS-2$
            case "venezuela bolivarian republic of" -> "Venezuela"; //$NON-NLS-1$ //$NON-NLS-2$
            case "tanzania united republic of" -> "Tanzania"; //$NON-NLS-1$ //$NON-NLS-2$
            case "moldova republic of" -> "Moldova"; //$NON-NLS-1$ //$NON-NLS-2$
            case "brunei darussalam" -> "Brunei"; //$NON-NLS-1$ //$NON-NLS-2$
            case "viet nam" -> "Vietnam"; //$NON-NLS-1$ //$NON-NLS-2$
            default -> title(value);
        };
        return CountryCatalog.COUNTRIES.contains(key(normalized)) || Set.of("Hong Kong", "Macau", "Czechia").contains(normalized) ? normalized : null;
    }

    String sector(String raw)
    {
        return switch (key(raw))
        {
            case "communication", "communications", "communication services", "telecommunication services" -> "Communication Services"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            case "consumer cyclical", "consumercyclical", "consumer discretionary" -> "Consumer Discretionary"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "consumer defensive", "consumerdefensive", "consumer staples" -> "Consumer Staples"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "energy" -> "Energy"; //$NON-NLS-1$ //$NON-NLS-2$
            case "financial services", "financialservices", "financial", "financials" -> "Financials"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            case "healthcare", "health care" -> "Health Care"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "industrial", "industrials" -> "Industrials"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "technology", "information technology" -> "Information Technology"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "basic materials", "basicmaterials", "materials" -> "Materials"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "real estate", "realestate" -> "Real Estate"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "utilities" -> "Utilities"; //$NON-NLS-1$ //$NON-NLS-2$
            case "other" -> "Other"; //$NON-NLS-1$ //$NON-NLS-2$
            default -> null;
        };
    }

    String assetClass(String raw)
    {
        return switch (key(raw))
        {
            case "equity", "stock", "stocks" -> "Equity"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "fixed income", "bond", "bonds" -> "Fixed Income"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            case "cash", "money market" -> "Cash"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "commodity", "commodities" -> "Commodity"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "real estate" -> "Real Estate"; //$NON-NLS-1$ //$NON-NLS-2$
            case "crypto", "cryptocurrency" -> "Crypto"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            case "other" -> "Other"; //$NON-NLS-1$ //$NON-NLS-2$
            default -> null;
        };
    }

    String region(String country)
    {
        String key = key(country);
        if (DefaultRegionMappingV1.NORTH_AMERICA.contains(key)) return "North America"; //$NON-NLS-1$
        if (DefaultRegionMappingV1.LATIN_AMERICA.contains(key)) return "Latin America"; //$NON-NLS-1$
        if (DefaultRegionMappingV1.EUROPE.contains(key)) return "Europe"; //$NON-NLS-1$
        if (DefaultRegionMappingV1.ASIA_PACIFIC.contains(key)) return "Asia Pacific"; //$NON-NLS-1$
        if (DefaultRegionMappingV1.MIDDLE_EAST.contains(key)) return "Middle East"; //$NON-NLS-1$
        if (DefaultRegionMappingV1.AFRICA.contains(key)) return "Africa"; //$NON-NLS-1$
        return "Other"; //$NON-NLS-1$
    }

    /** The only geographic scheme today; its explicit version allows future schemes without persistence changes. */
    private static final class DefaultRegionMappingV1
    {
        static final java.util.Set<String> NORTH_AMERICA = set("united states", "canada", "mexico", "bermuda", "greenland"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        static final java.util.Set<String> LATIN_AMERICA = set("brazil", "argentina", "chile", "colombia", "peru", "uruguay", "panama", "costa rica"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
        static final java.util.Set<String> EUROPE = set("united kingdom", "germany", "france", "switzerland", "netherlands", "spain", "italy", "sweden", "denmark", "norway", "finland", "belgium", "austria", "ireland", "portugal", "poland", "czech republic", "czechia", "greece", "luxembourg", "iceland", "russia", "turkey", "romania", "hungary", "bulgaria", "croatia", "slovakia", "slovenia", "serbia", "ukraine", "estonia", "latvia", "lithuania", "cyprus", "malta", "liechtenstein", "monaco", "moldova"); //$NON-NLS-1$
        static final java.util.Set<String> ASIA_PACIFIC = set("japan", "china", "hong kong", "taiwan", "south korea", "india", "australia", "new zealand", "singapore", "indonesia", "malaysia", "thailand", "philippines", "vietnam", "pakistan", "bangladesh", "sri lanka", "kazakhstan", "mongolia", "cambodia", "brunei", "macau"); //$NON-NLS-1$
        static final java.util.Set<String> MIDDLE_EAST = set("israel", "saudi arabia", "united arab emirates", "qatar", "kuwait", "bahrain", "oman", "jordan"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
        static final java.util.Set<String> AFRICA = set("south africa", "egypt", "morocco", "nigeria", "kenya", "ghana", "tunisia", "algeria", "angola", "botswana", "ethiopia", "mauritius", "namibia", "senegal", "tanzania", "uganda", "zambia", "zimbabwe"); //$NON-NLS-1$
        private static java.util.Set<String> set(String... values) { return java.util.Set.of(values); }
    }

    private static final class CountryCatalog
    {
        static final Set<String> COUNTRIES = java.util.stream.Stream.concat(java.util.Arrays.stream(Locale.getISOCountries())
                        .map(code -> new Locale.Builder().setRegion(code).build().getDisplayCountry(Locale.ENGLISH))
                        .map(ClassificationNormalization::key), java.util.stream.Stream.of("russia", "turkey", "south korea", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                                        "iran", "bolivia", "venezuela", "tanzania", "moldova", "brunei", "vietnam")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static String key(String raw)
    {
        return Normalizer.normalize(raw == null ? "" : raw, Normalizer.Form.NFD).replaceAll("\\p{M}", "") //$NON-NLS-1$ //$NON-NLS-2$
                        .toLowerCase(Locale.ROOT).replace('&', ' ').replaceAll("[^a-z0-9]+", " ").strip(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String title(String value)
    {
        return java.util.Arrays.stream(value.split(" ")).map(word -> word.isEmpty() ? word //$NON-NLS-1$
                        : Character.toUpperCase(word.charAt(0)) + word.substring(1)).collect(java.util.stream.Collectors.joining(" ")); //$NON-NLS-1$
    }

    private static String safe(String raw) { return raw == null ? "(empty)" : raw.replaceAll("[\\r\\n]", " "); } //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
}
