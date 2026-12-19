package name.abuchen.portfolio.headless;

import java.util.EnumMap;
import java.util.Map;

final class ClassificationSources
{
    private ClassificationSources() {}

    static Map<AutomaticTaxonomy, ClassificationDimensionSource> of(ClassificationSourceQuality quality,
                    ClassificationExposureBasis basis, AutomaticTaxonomy... dimensions)
    {
        Map<AutomaticTaxonomy, ClassificationDimensionSource> answer = new EnumMap<>(AutomaticTaxonomy.class);
        for (AutomaticTaxonomy dimension : dimensions)
            answer.put(dimension, new ClassificationDimensionSource(quality, basis));
        return Map.copyOf(answer);
    }

    static Map<AutomaticTaxonomy, ClassificationDimensionSource> combine(
                    Map<AutomaticTaxonomy, ClassificationDimensionSource> first,
                    Map<AutomaticTaxonomy, ClassificationDimensionSource> second)
    {
        Map<AutomaticTaxonomy, ClassificationDimensionSource> answer = new EnumMap<>(AutomaticTaxonomy.class);
        answer.putAll(first);
        answer.putAll(second);
        return Map.copyOf(answer);
    }
}
