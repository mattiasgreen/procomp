package procomp.core.project;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable environment variable overlay tracking per-key {@link EnvProvenance} whose
 * {@link #toString()} redacts all secret values.
 */
public record SecretEnv(Map<String, String> values, Map<String, EnvProvenance> provenance) {

    public static final SecretEnv EMPTY = new SecretEnv(Map.of(), Map.of());

    public SecretEnv(Map<String, String> values) {
        this(values, defaultEnvFileProvenance(values));
    }

    public SecretEnv {
        Objects.requireNonNull(values, "values must not be null");
        Objects.requireNonNull(provenance, "provenance must not be null");
        values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        Map<String, EnvProvenance> normalized = new LinkedHashMap<>();
        for (String key : values.keySet()) {
            EnvProvenance source = provenance.get(key);
            normalized.put(key, source == null ? EnvProvenance.EnvFile.INSTANCE : source);
        }
        provenance = Collections.unmodifiableMap(normalized);
    }

    public static SecretEnv of(Map<String, String> values) {
        return new SecretEnv(values);
    }

    public static SecretEnv of(Map<String, String> values, Map<String, EnvProvenance> provenance) {
        return new SecretEnv(values, provenance);
    }

    public Set<String> keys() {
        return values.keySet();
    }

    public Map<String, String> asMap() {
        return values;
    }

    public EnvProvenance provenanceOf(String key) {
        Objects.requireNonNull(key, "key must not be null");
        EnvProvenance source = provenance.get(key);
        return source == null ? EnvProvenance.EnvFile.INSTANCE : source;
    }

    /**
     * Returns an ordered map of key -> safe display value, showing {@code procomp.json} literals
     * while masking {@code .env} and {@code ${env:VAR}} host-environment values.
     */
    public Map<String, String> displayValues() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            String key = entry.getKey();
            EnvProvenance source = provenanceOf(key);
            out.put(key, source.formatDisplayValue(entry.getValue()));
        }
        return Collections.unmodifiableMap(out);
    }

    private static Map<String, EnvProvenance> defaultEnvFileProvenance(Map<String, String> values) {
        Objects.requireNonNull(values, "values must not be null");
        Map<String, EnvProvenance> map = new LinkedHashMap<>();
        for (String key : values.keySet()) {
            map.put(key, EnvProvenance.EnvFile.INSTANCE);
        }
        return map;
    }

    @Override
    public String toString() {
        return "SecretEnv[keys=" + values.keySet() + "]";
    }
}
