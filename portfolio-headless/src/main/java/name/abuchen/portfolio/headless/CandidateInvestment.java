package name.abuchen.portfolio.headless;

import java.util.Map;

/** Already-filtered purchase vehicle. Vectors follow each active taxonomy's canonical
 * preorder, including root/internal exposures. No discovery or security-type policy in the QP. */
record CandidateInvestment(String id, long holding, Map<String, Exposure> taxonomies)
{
    record Exposure(long[] classificationWeights, double[] deviationEffects) {}
}
