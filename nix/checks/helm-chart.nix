# checks.helm-chart: deploy/helm/containercontainer lints (helm lint --strict) and renders as intended, offline.
#
#   - defaults: a single-replica StatefulSet with a var PVC at /var/opt/jfrog/artifactory, running as 1030:1030
#     non-root, probes on ping (startup, liveness) and readiness, no initial-admin environment, no Secret object;
#   - every option set: INITIAL_ADMIN_TOKEN_FILE=/run/secrets/initial-admin/token from a read-only Secret mount,
#     INITIAL_ADMIN_PASSWORD_FILE from its own read-only mount, the master key from a secretKeyRef, and
#     -Dartifactory.security.externalAdminGroups in JAVA_OPTIONS;
#   - dapr.enabled adds the Dapr sidecar annotations (none by default) and dapr.eventsPubsub the UEM v2 over Dapr
#     system properties, dapr.eventRelayPubsub the event table relay's, dapr.scheduledJobs the Dapr scheduler
#     system properties and dapr.io/app-port, dapr.jfbusPubsub the JFBus over Dapr ones; any of them without
#     dapr.enabled fails the render;
#   - replicas other than 1 fail the render;
#   - values.yaml sets no password, token or key value, and no render contains a Secret or a default credential.
{
  runCommand,
  kubernetes-helm,
  gnugrep,
  chart,
}:
runCommand "check-helm-chart"
  {
    nativeBuildInputs = [
      kubernetes-helm
      gnugrep
    ];
  }
  ''
    export HOME=$TMPDIR HELM_CACHE_HOME=$TMPDIR/cache HELM_CONFIG_HOME=$TMPDIR/config HELM_DATA_HOME=$TMPDIR/data
    cp -r ${chart} chart && chmod -R u+w chart
    fail() { echo "helm chart check failed: $*" >&2; exit 1; }
    has() { grep -qF -- "$2" "$1" || fail "$1 lacks: $2"; }
    lacks() { ! grep -qiE -- "$2" "$1" || fail "$1 has: $2"; }

    helm lint --strict chart

    helm template t chart > default.yaml
    has default.yaml 'kind: StatefulSet'
    has default.yaml 'replicas: 1'
    has default.yaml 'mountPath: /var/opt/jfrog/artifactory'
    has default.yaml 'storage: 20Gi'
    has default.yaml 'runAsUser: 1030'
    has default.yaml 'runAsNonRoot: true'
    has default.yaml 'path: /artifactory/api/system/ping'
    has default.yaml 'path: /artifactory/api/v1/system/readiness'
    lacks default.yaml 'INITIAL_ADMIN|JAVA_OPTIONS|secretName'
    lacks default.yaml 'dapr'

    helm template t chart --set dapr.enabled=true --set dapr.eventsPubsub=pubsub --set dapr.config=tracing \
      --set-string 'podAnnotations.example\.com/x=y' > dapr.yaml
    has dapr.yaml 'dapr.io/enabled: "true"'
    has dapr.yaml 'dapr.io/app-id: "t-containercontainer"'
    has dapr.yaml 'dapr.io/max-body-size: "4Mi"'
    has dapr.yaml 'dapr.io/config: "tracing"'
    has dapr.yaml 'example.com/x: "y"'
    has dapr.yaml 'value: "-Dartifactory.uemv2.publisher.enabled=true -Dartifactory.uemv2.publisher.transport=dapr -Dartifactory.uemv2.dapr.pubsub=pubsub"'
    lacks dapr.yaml 'dapr.io/app-port'
    if helm template t chart --set dapr.eventsPubsub=pubsub > /dev/null 2> dapr.err; then
      fail "dapr.eventsPubsub rendered without dapr.enabled"
    fi
    has dapr.err 'dapr.eventsPubsub needs dapr.enabled=true'
    lacks dapr.yaml 'jfbus'

    helm template t chart --set dapr.enabled=true --set dapr.jfbusPubsub=events > jfbus.yaml
    has jfbus.yaml 'value: "-Dartifactory.jfbus.working.mode=SHADOW -Dartifactory.async.event.dispatcher.enabled=true -Dartifactory.jfbus.transport=dapr -Dartifactory.jfbus.dapr.pubsub=events"'
    lacks jfbus.yaml 'uemv2'
    if helm template t chart --set dapr.jfbusPubsub=events > /dev/null 2> jfbus.err; then
      fail "dapr.jfbusPubsub rendered without dapr.enabled"
    fi
    has jfbus.err 'dapr.jfbusPubsub needs dapr.enabled=true'

    helm template t chart --set dapr.enabled=true --set dapr.eventRelayPubsub=pubsub > relay.yaml
    has relay.yaml 'value: "-Dartifactory.dapr.eventRelay.enabled=true -Dartifactory.dapr.eventRelay.pubsub=pubsub -Dartifactory.dapr.eventRelay.statestore=statestore"'
    lacks dapr.yaml 'eventRelay'
    if helm template t chart --set dapr.eventRelayPubsub=pubsub > /dev/null 2> relay.err; then
      fail "dapr.eventRelayPubsub rendered without dapr.enabled"
    fi
    has relay.err 'dapr.eventRelayPubsub needs dapr.enabled=true'

    helm template t chart --set dapr.enabled=true --set dapr.scheduledJobs=true > jobs.yaml
    has jobs.yaml 'dapr.io/app-port: "3001"'
    has jobs.yaml 'value: "-Dartifactory.scheduler.transport=dapr -Dartifactory.scheduler.dapr.appPort=3001"'
    lacks jobs.yaml 'uemv2'
    if helm template t chart --set dapr.scheduledJobs=true > /dev/null 2> jobs.err; then
      fail "dapr.scheduledJobs rendered without dapr.enabled"
    fi
    has jobs.err 'dapr.scheduledJobs needs dapr.enabled=true'

    helm template t chart \
      --set initialAdmin.tokenSecret.name=setup-token \
      --set initialAdmin.temporaryPasswordSecret.name=temp-password \
      --set masterKeySecret.name=master-key \
      --set 'security.externalAdminGroups={ops,sre}' \
      --set javaOptions=-Xmx4g > full.yaml
    has full.yaml 'value: /run/secrets/initial-admin/token'
    has full.yaml 'mountPath: /run/secrets/initial-admin'
    has full.yaml 'secretName: setup-token'
    has full.yaml 'value: /run/secrets/initial-admin-password/password'
    has full.yaml 'secretName: temp-password'
    has full.yaml 'name: master-key'
    has full.yaml 'value: "-Dartifactory.security.externalAdminGroups=ops,sre -Xmx4g"'
    [ "$(grep -c 'readOnly: true' full.yaml)" = 2 ] || fail "secret mounts are not both read-only"

    if helm template t chart --set replicas=2 > /dev/null 2> replicas.err; then fail "replicas=2 rendered"; fi
    has replicas.err 'replicas must be 1'
    if helm template t chart --set 'security.externalAdminGroups={a,b c}' > /dev/null 2> groups.err; then
      fail "a group with a space rendered"
    fi

    lacks chart/values.yaml '^[[:space:]]*[a-z]*(password|token|masterkey)[a-z]*:[[:space:]]*[^#[:space:]]'
    for f in default.yaml full.yaml; do
      lacks $f 'kind: Secret'
      lacks $f 'admin:password|password=password'
    done
    echo "helm chart: lint, default and full renders, replica and group guards, no password values: ok"
    touch $out
  ''
