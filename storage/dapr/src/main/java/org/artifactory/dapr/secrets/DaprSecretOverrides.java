package org.artifactory.dapr.secrets;

import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.DaprException;

import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The secrets the fork reads from a Dapr secret store (S10 of docs/dapr-migration.md): one secret (by default
 * {@code artifactory}) whose keys name what they replace.
 * <ul>
 *     <li>a {@code system.yaml} key, for example {@code shared.security.masterKey} (the master key),
 *     {@code shared.database.password}, {@code shared.database.username}, {@code shared.database.url} or
 *     {@code shared.security.joinKey}: the value wins over {@code system.yaml}, the environment and the
 *     {@code master.key} file, which stay the fallback for every key the secret does not hold;</li>
 *     <li>{@code binarystore.<providerId>.<param>}: a parameter of that provider in {@code binarystore.xml}, for
 *     example {@code binarystore.s3-storage-v3.credential}; the file needs neither the value nor its encrypted
 *     form.</li>
 * </ul>
 * The secret is read once, at startup. In Kubernetes it is a Secret read through Dapr's Kubernetes secret store;
 * self-hosted, a {@code secretstores.local.file} JSON file with {@code multiValued: true} (see components/).
 */
public final class DaprSecretOverrides {

    public static final String BINARYSTORE_PREFIX = "binarystore.";

    private final Map<String, String> values;

    public DaprSecretOverrides(Map<String, String> values) {
        this.values = Collections.unmodifiableMap(new TreeMap<>(values));
    }

    /**
     * Reads secret {@code name} from {@code store}.
     *
     * @throws DaprException when the sidecar cannot answer or the secret does not exist: startup fails rather
     *                       than silently running on the file values
     */
    public static DaprSecretOverrides load(DaprClient client, String store, String name) {
        try {
            return new DaprSecretOverrides(client.getSecret(store, name));
        } catch (DaprException e) {
            throw new DaprException("Cannot read secret '" + name + "' from Dapr secret store '" + store
                    + "': " + e.getMessage(), e);
        }
    }

    /** The value for {@code key}, or empty when the secret does not hold it. */
    public Optional<String> get(String key) {
        return Optional.ofNullable(values.get(key));
    }

    /** The key names the secret holds (never the values, so they can be logged). */
    public Set<String> keys() {
        return new TreeSet<>(values.keySet());
    }

    /** The {@code binarystore.xml} parameters the secret holds for provider {@code providerId}: name to value. */
    public Map<String, String> binaryStoreParams(String providerId) {
        String prefix = BINARYSTORE_PREFIX + providerId + ".";
        Map<String, String> params = new TreeMap<>();
        values.forEach((key, value) -> {
            if (key.startsWith(prefix) && key.length() > prefix.length()) {
                params.put(key.substring(prefix.length()), value);
            }
        });
        return params;
    }
}
