package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class ClassificationApiDtos
{
    private ClassificationApiDtos() {}

    record ClassificationWeight(String classificationId, String name, BigDecimal weight) {}
    record SecurityTaxonomyClassification(String taxonomyId, String taxonomyKey, String taxonomyName, String mode,
                    String status, List<ClassificationWeight> assignments, List<ClassificationWeight> proposal,
                    String provider, String providerQuality, String exposureBasis, String providerVersion,
                    Integer normalizationVersion, LocalDate asOfDate, OffsetDateTime lastRefreshedAt, String message) {}
    record SecurityClassifications(UUID securityId, String securityName, List<SecurityTaxonomyClassification> taxonomies,
                    ResearchDisclosure aiResearch)
    {
        SecurityClassifications(UUID securityId, String securityName, List<SecurityTaxonomyClassification> taxonomies)
        {
            this(securityId, securityName, taxonomies, null);
        }
    }

    record ResearchDisclosure(String recipient, Map<String, String> identifiers) {}
    record ResearchRequest(String recipient, Map<String, String> identifiers, String taxonomyKey) {}
    record ResearchApplyRequest(UUID token) {}
    record ResearchSource(String url, String title) {}
    record ResearchDimension(String taxonomyKey, String taxonomyName, List<ClassificationWeight> assignments,
                    BigDecimal unclassifiedWeight, LocalDate asOfDate, List<ResearchSource> sources,
                    List<ClassificationWeight> previousAssignments) {}
    record ResearchPreview(UUID token, List<ResearchDimension> dimensions) {}
    record ManualClassificationRequest(String mode, List<ManualWeight> assignments) {}
    record ManualWeight(String classificationName, BigDecimal weight) {}
    record ClassificationDimensionCoverage(String taxonomyKey, String taxonomyName, int classified, int held) {}
    record ClassificationCoverage(int heldSecurities, List<ClassificationDimensionCoverage> dimensions,
                    Map<String, Integer> statuses, Map<String, Integer> providers) {}
    record StoredProposal(Map<String, Integer> assignments, List<String> warnings, String provider, String providerKey,
                    String providerQuality, String exposureBasis, String providerVersion, Integer normalizationVersion,
                    LocalDate asOfDate) {}
}
