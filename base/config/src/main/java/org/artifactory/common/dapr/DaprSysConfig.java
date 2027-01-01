package org.artifactory.common.dapr;

import com.jfrog.sysconf.SysConfig;
import org.artifactory.dapr.DaprClient;
import org.artifactory.dapr.DaprSidecarSettings;
import org.artifactory.dapr.secrets.DaprSecretOverrides;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The system configuration with secrets from a Dapr secret store (S10 of docs/dapr-migration.md) in front: a key the
 * secret holds answers from the secret, every other key from {@code system.yaml}, the {@code JF_} environment and the
 * defaults exactly as {@link SysConfig} does. A service key such as {@code artifactory.database.password} also
 * answers from the secret's shared form ({@code shared.database.password}), as {@link SysConfig} itself falls back.
 * <p>
 * Everything that reads the master key, the join key or the database settings goes through {@link #get(String)}
 * ({@code SysConfigHelper.getMasterKey()}, {@code DbProperties}), so they all see the same values without changes at
 * the call sites. Off (the default) unless {@code shared.dapr.secrets.store} names a secret store.
 */
public final class DaprSysConfig extends SysConfig {

    private static final Logger log = LoggerFactory.getLogger(DaprSysConfig.class);

    private final DaprSecretOverrides secrets;

    DaprSysConfig(String homeDirPath, DaprSecretOverrides secrets) {
        super(homeDirPath, null, null, null, null);
        this.secrets = Objects.requireNonNull(secrets, "secrets");
    }

    /**
     * {@code base} itself when the Dapr secret store is off; otherwise the same configuration with the secret in
     * front, after waiting for the sidecar. Fails when the sidecar or the secret cannot be read: with a secret store
     * configured, starting on the file values instead would hide the misconfiguration.
     *
     * @param homeDirPath the home {@code base} was built for (null to detect it the same way)
     * @param env         the process environment ({@code DAPR_HTTP_*}, {@code DAPR_API_TOKEN})
     */
    public static SysConfig wrapIfEnabled(String homeDirPath, SysConfig base, Map<String, String> env) {
        DaprSidecarSettings settings = DaprSidecarSettings.from(base::get);
        if (!settings.secretsEnabled()) {
            return base;
        }
        DaprClient client = settings.client(env);
        return wrap(homeDirPath, settings, client, DaprSidecarSettings.Sleeper.THREAD);
    }

    static DaprSysConfig wrap(String homeDirPath, DaprSidecarSettings settings, DaprClient client,
            DaprSidecarSettings.Sleeper sleeper) {
        settings.awaitHealthy(client, sleeper);
        DaprSecretOverrides secrets = DaprSecretOverrides.load(client, settings.secretStore(),
                settings.secretName());
        log.info("System configuration: key(s) {} from secret '{}' of Dapr secret store '{}'", secrets.keys(),
                settings.secretName(), settings.secretStore());
        return new DaprSysConfig(homeDirPath, secrets);
    }

    @Override
    public Optional<String> get(String key) {
        if (secrets == null) {
            // called from SysConfig's constructor, before this class's fields are set
            return super.get(key);
        }
        Optional<String> secret = secrets.get(key);
        if (secret.isEmpty()) {
            String shared = toSharedKey(key);
            if (!shared.equals(key)) {
                secret = secrets.get(shared);
            }
        }
        return secret.isPresent() ? secret : super.get(key);
    }

    /** The secret read at startup; also the source of binary store credentials. */
    public DaprSecretOverrides getSecrets() {
        return secrets;
    }
}
