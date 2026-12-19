package name.abuchen.portfolio.headless;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;

import org.jooq.JSONB;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

final class TaxonomyDataJson
{
    private static final ObjectMapper JSON = new ObjectMapper();

    private TaxonomyDataJson()
    {
    }

    static JSONB write(Map<String, Object> values)
    {
        if (values == null || values.isEmpty())
            return null;

        ObjectNode root = JSON.createObjectNode();
        values.forEach((key, value) -> {
            ObjectNode item = root.putObject(key);
            if (value == null)
                item.put("type", "NULL"); //$NON-NLS-1$ //$NON-NLS-2$
            else if (value instanceof String string)
                item.put("type", "STRING").put("value", string); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            else if (value instanceof Boolean bool)
                item.put("type", "BOOLEAN").put("value", bool); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            else if (value instanceof Integer integer)
                item.put("type", "INTEGER").put("value", integer); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            else
                throw new IllegalArgumentException("Unsupported PP classification data type: " //$NON-NLS-1$
                                + value.getClass().getName());
        });
        return JSONB.valueOf(root.toString());
    }

    static Map<String, Object> read(JSONB json)
    {
        Map<String, Object> values = new LinkedHashMap<>();
        if (json == null)
            return values;
        try
        {
            JsonNode root = JSON.readTree(json.data());
            root.properties().forEach(entry -> {
                JsonNode item = entry.getValue();
                Object value = switch (item.path("type").asText()) //$NON-NLS-1$
                {
                    case "NULL" -> null; //$NON-NLS-1$
                    case "STRING" -> item.path("value").asText(); //$NON-NLS-1$ //$NON-NLS-2$
                    case "BOOLEAN" -> item.path("value").asBoolean(); //$NON-NLS-1$ //$NON-NLS-2$
                    case "INTEGER" -> item.path("value").asInt(); //$NON-NLS-1$ //$NON-NLS-2$
                    default -> throw new IllegalArgumentException("Unsupported stored classification data type: " //$NON-NLS-1$
                                    + item.path("type").asText()); //$NON-NLS-1$
                };
                values.put(entry.getKey(), value);
            });
            return values;
        }
        catch (JsonProcessingException e)
        {
            throw new IllegalArgumentException("Malformed stored classification data", e); //$NON-NLS-1$
        }
    }

    static JSONB writeStrings(List<String> values)
    {
        return values == null ? null : JSONB.valueOf(JSON.valueToTree(values).toString());
    }

    static List<String> readStrings(JSONB json)
    {
        if (json == null)
            return null;
        try
        {
            return JSON.readerForListOf(String.class).readValue(json.data());
        }
        catch (JsonProcessingException e)
        {
            throw new IllegalArgumentException("Malformed stored taxonomy dimensions", e); //$NON-NLS-1$
        }
    }
}
