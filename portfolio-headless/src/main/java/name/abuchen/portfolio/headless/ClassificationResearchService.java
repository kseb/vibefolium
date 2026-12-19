package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.AutomaticTaxonomy.COUNTRY;
import static name.abuchen.portfolio.headless.AutomaticTaxonomy.REGION;
import static name.abuchen.portfolio.headless.ClassificationPersistenceService.eligibleForResearch;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import name.abuchen.portfolio.headless.ClassificationApiDtos.ClassificationWeight;
import name.abuchen.portfolio.headless.ClassificationApiDtos.ResearchDimension;
import name.abuchen.portfolio.headless.ClassificationApiDtos.ResearchDisclosure;
import name.abuchen.portfolio.headless.ClassificationApiDtos.ResearchPreview;
import name.abuchen.portfolio.headless.ClassificationApiDtos.SecurityClassifications;
import name.abuchen.portfolio.headless.ClassificationApiDtos.SecurityTaxonomyClassification;
import name.abuchen.portfolio.headless.ClassificationPersistenceService.Candidate;
import name.abuchen.portfolio.headless.ClassificationPersistenceService.Dimension;
import name.abuchen.portfolio.headless.ClassificationResearchProvider.SearchFailure;
import name.abuchen.portfolio.model.Classification;

/**
 * Web-only extension of the managed taxonomies. Portfolio Performance supplies the
 * assignment model and allocation calculations. Research supplies evidence for
 * missing assignments before the regular persistence path updates that model.
 */
@Service
@SuppressWarnings("nls")
class ClassificationResearchService
{
    private static final Logger LOG = LoggerFactory.getLogger(ClassificationResearchService.class);
    private static final Duration PREVIEW_TTL = Duration.ofMinutes(15);
    private static final int MAX_PENDING = 256;
    private static final int MAX_CONCURRENT_SEARCHES = 8;

    private final ClassificationPersistenceService persistence;
    private final ClassificationResearchProvider provider;
    private final Clock clock;
    private final Set<ResearchKey> inFlight = new HashSet<>();
    private final LinkedHashMap<ResearchKey, Pending> pending = new LinkedHashMap<>();

    private record ResearchKey(UUID userId, UUID workspaceId, UUID securityId) {}
    private record Pending(UUID token, Instant expiresAt, Candidate candidate, Map<AutomaticTaxonomy, Dimension> dimensions,
                    SecurityTaxonomyClassification replacement) {}

    static final class RequestError extends ResponseStatusException
    {
        RequestError(HttpStatus status, String reason)
        {
            super(status, reason);
        }
    }

    @Autowired
    ClassificationResearchService(ClassificationPersistenceService persistence, ClassificationResearchProvider provider)
    {
        this(persistence, provider, Clock.systemUTC());
    }

    ClassificationResearchService(ClassificationPersistenceService persistence, ClassificationResearchProvider provider, Clock clock)
    {
        this.persistence = persistence;
        this.provider = provider;
        this.clock = clock;
    }

    SecurityClassifications withDisclosure(UUID workspaceId, SecurityClassifications details)
    {
        if (!provider.enabled() || details.taxonomies().stream().noneMatch(taxonomy -> researchableTaxonomy(taxonomy) || !taxonomy.assignments().isEmpty()))
            return details;

        var identifiers = identifiers(persistence.researchSecurity(workspaceId, details.securityId()));
        if (identifiers.isEmpty())
            return details;
        return new SecurityClassifications(details.securityId(), details.securityName(), details.taxonomies(),
                        new ResearchDisclosure(provider.recipient(), identifiers));
    }

    ResearchPreview preview(UUID userId, UUID workspaceId, UUID suppliedId, ResearchDisclosure consent,
                    String taxonomyKey)
    {
        if (!provider.enabled())
            throw new RequestError(HttpStatus.SERVICE_UNAVAILABLE, "AI classification research is unavailable.");
        var security = persistence.researchSecurity(workspaceId, suppliedId);
        var identifiers = identifiers(security);
        if (identifiers.isEmpty() || !new ResearchDisclosure(provider.recipient(), identifiers).equals(consent))
            throw new RequestError(HttpStatus.CONFLICT, "The data for AI search changed. Reload this security.");
        var details = persistence.details(workspaceId, security.id());
        SecurityTaxonomyClassification replacement = taxonomyKey == null ? null : details.taxonomies().stream()
                        .filter(taxonomy -> taxonomy.taxonomyKey().equals(taxonomyKey) && !taxonomy.assignments().isEmpty())
                        .findFirst().orElseThrow(() -> new RequestError(HttpStatus.CONFLICT,
                                        "Classifications changed. Start a new AI search."));
        if (replacement == null && details.taxonomies().stream().noneMatch(ClassificationResearchService::researchableTaxonomy))
            return new ResearchPreview(null, List.of());

        var key = new ResearchKey(userId, workspaceId, security.id());
        begin(key);
        try
        {
            var findings = provider.research(identifiers);
            var dimensions = new EnumMap<AutomaticTaxonomy, Dimension>(AutomaticTaxonomy.class);
            var preview = new ArrayList<ResearchDimension>();
            var countryEligible = details.taxonomies().stream()
                            .anyMatch(taxonomy -> COUNTRY.key.equals(taxonomy.taxonomyKey()) && eligibleForResearch(taxonomy));
            for (var taxonomy : AutomaticTaxonomy.values())
            {
                var finding = findings.get(taxonomy);
                var eligible = details.taxonomies().stream()
                                .filter(detail -> detail.taxonomyKey().equals(taxonomy.key))
                                .filter(detail -> replacement == null ? eligibleForResearch(detail) : detail.equals(replacement)).findFirst();
                if (finding == null || eligible.isEmpty() || replacement == null && taxonomy == REGION && !countryEligible)
                    continue;
                var dimension = finding.dimension();
                dimensions.put(taxonomy, dimension);
                var assignments = dimension.assignments().entrySet().stream().sorted(Map.Entry.comparingByKey())
                                .map(entry -> new ClassificationWeight(null, entry.getKey(),
                                                BigDecimal.valueOf(entry.getValue()).movePointLeft(2))).toList();
                int assignedWeight = dimension.assignments().values().stream().mapToInt(Integer::intValue).sum();
                var unclassifiedWeight = BigDecimal.valueOf(Classification.ONE_HUNDRED_PERCENT - assignedWeight)
                                .movePointLeft(2);
                preview.add(new ResearchDimension(taxonomy.key, eligible.get().taxonomyName(), assignments,
                                unclassifiedWeight, dimension.snapshot().asOfDate(), finding.sources(),
                                replacement == null ? List.of() : replacement.assignments()));
            }
            if (dimensions.isEmpty())
                return new ResearchPreview(null, List.of());
            UUID token = remember(key, new Candidate(workspaceId, security, false, false), dimensions, replacement);
            return new ResearchPreview(token, List.copyOf(preview));
        }
        catch (HttpTimeoutException ex)
        {
            throw new RequestError(HttpStatus.GATEWAY_TIMEOUT, "The AI search timed out. Try again.");
        }
        catch (SearchFailure ex)
        {
            LOG.warn("AI classification research failed for {}: reason={}, upstreamStatus={}", provider.recipient(),
                            ex.kind(), ex.httpStatus() == 0 ? "-" : Integer.toString(ex.httpStatus()));
            throw new RequestError(HttpStatus.BAD_GATEWAY, failureMessage(ex));
        }
        catch (IOException ex)
        {
            LOG.warn("AI classification research could not reach {}: {}", provider.recipient(), ex.getClass().getSimpleName());
            throw new RequestError(HttpStatus.BAD_GATEWAY, "The AI search provider could not complete the search.");
        }
        catch (InterruptedException ex)
        {
            Thread.currentThread().interrupt();
            throw new RequestError(HttpStatus.SERVICE_UNAVAILABLE, "AI classification research is unavailable.");
        }
        finally
        {
            finish(key);
        }
    }

    static String failureMessage(SearchFailure failure)
    {
        return switch (failure.kind())
        {
            case NO_SEARCH -> "The AI provider did not run a web search.";
            case NO_SOURCES -> "The AI provider returned no verifiable web sources for this classification.";
            case NO_ANSWER -> "The AI provider returned no complete classification.";
            case INVALID_RESPONSE -> "The AI provider returned an unreadable classification.";
            case HTTP -> switch (failure.httpStatus())
            {
                case 401, 403 -> "The AI provider denied access. Check the API key and its permissions.";
                case 402, 429 -> "The AI provider reports a billing or usage limit. Try again later or check your provider account.";
                case 404 -> "The configured AI model or endpoint is unavailable.";
                case 400, 422 -> "The AI provider rejected the search request. Check the configured model and its web search support.";
                default -> "The AI search provider could not complete the search.";
            };
        };
    }

    SecurityClassifications apply(UUID userId, UUID workspaceId, UUID suppliedId, UUID token)
    {
        if (!provider.enabled())
            throw new RequestError(HttpStatus.SERVICE_UNAVAILABLE, "AI classification research is unavailable.");
        var security = persistence.researchSecurity(workspaceId, suppliedId);
        var proposal = take(new ResearchKey(userId, workspaceId, security.id()), token);
        return withDisclosure(workspaceId, persistence.applyResearch(proposal.candidate(), proposal.dimensions(),
                        proposal.replacement()));
    }

    private synchronized void begin(ResearchKey key)
    {
        if (inFlight.contains(key))
            throw new RequestError(HttpStatus.CONFLICT, "An AI search is already running for this security.");
        if (inFlight.size() >= MAX_CONCURRENT_SEARCHES)
            throw new RequestError(HttpStatus.TOO_MANY_REQUESTS, "AI search is busy. Try again shortly.");
        inFlight.add(key);
    }

    private synchronized void finish(ResearchKey key)
    {
        inFlight.remove(key);
    }

    private synchronized UUID remember(ResearchKey key, Candidate candidate, Map<AutomaticTaxonomy, Dimension> dimensions,
                    SecurityTaxonomyClassification replacement)
    {
        Instant now = clock.instant();
        pending.values().removeIf(proposal -> !proposal.expiresAt().isAfter(now));
        pending.remove(key);
        if (pending.size() >= MAX_PENDING)
            pending.pollFirstEntry();
        UUID token = UUID.randomUUID();
        pending.put(key, new Pending(token, now.plus(PREVIEW_TTL), candidate, Map.copyOf(dimensions), replacement));
        return token;
    }

    private synchronized Pending take(ResearchKey key, UUID token)
    {
        var candidate = pending.get(key);
        if (candidate == null || !candidate.expiresAt().isAfter(clock.instant()) || !candidate.token().equals(token))
            throw new RequestError(HttpStatus.CONFLICT, "This AI preview has expired or changed. Start a new AI search.");
        pending.remove(key);
        return candidate;
    }

    private static boolean researchableTaxonomy(SecurityTaxonomyClassification taxonomy)
    {
        // Region is derived from the same researched Country assignment.
        return !REGION.key.equals(taxonomy.taxonomyKey()) && eligibleForResearch(taxonomy);
    }

    private static Map<String, String> identifiers(ClassificationSecurity security)
    {
        var isin = strip(security.isin());
        if (!isin.isEmpty())
            return Map.of("isin", isin);

        var name = strip(security.name());
        if (name.isEmpty())
            return Map.of();
        var wkn = strip(security.wkn());
        if (!wkn.isEmpty())
            return Map.of("name", name, "wkn", wkn);
        var ticker = strip(security.ticker());
        return ticker.isEmpty() ? Map.of("name", name) : Map.of("name", name, "ticker", ticker);
    }

    private static String strip(String value)
    {
        return value == null ? "" : value.strip();
    }
}
