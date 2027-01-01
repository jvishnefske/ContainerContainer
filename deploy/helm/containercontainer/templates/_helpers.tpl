{{/* Name of the chart, overridable. */}}
{{- define "containercontainer.name" -}}
{{- default .Chart.Name .Values.nameOverride | trunc 63 | trimSuffix "-" }}
{{- end }}

{{/* Full name of the release's objects. */}}
{{- define "containercontainer.fullname" -}}
{{- if .Values.fullnameOverride }}
{{- .Values.fullnameOverride | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- $name := default .Chart.Name .Values.nameOverride }}
{{- if contains $name .Release.Name }}
{{- .Release.Name | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- printf "%s-%s" .Release.Name $name | trunc 63 | trimSuffix "-" }}
{{- end }}
{{- end }}
{{- end }}

{{- define "containercontainer.selectorLabels" -}}
app.kubernetes.io/name: {{ include "containercontainer.name" . }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end }}

{{- define "containercontainer.labels" -}}
helm.sh/chart: {{ printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" }}
{{ include "containercontainer.selectorLabels" . }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end }}

{{/* JAVA_OPTIONS: the external admin groups as a system property, UEM v2 over Dapr, then the user's options. */}}
{{- define "containercontainer.javaOptions" -}}
{{- $opts := list }}
{{- with .Values.security.externalAdminGroups }}
{{- range . }}
{{- if or (contains "," .) (contains " " .) }}
{{- fail (printf "security.externalAdminGroups: group %q must not contain a comma or a space" .) }}
{{- end }}
{{- end }}
{{- $opts = append $opts (printf "-Dartifactory.security.externalAdminGroups=%s" (join "," .)) }}
{{- end }}
{{- with .Values.dapr.eventsPubsub }}
{{- if not $.Values.dapr.enabled }}
{{- fail "dapr.eventsPubsub needs dapr.enabled=true (the events go through the Dapr sidecar)" }}
{{- end }}
{{- $opts = append $opts (printf "-Dartifactory.uemv2.publisher.enabled=true -Dartifactory.uemv2.publisher.transport=dapr -Dartifactory.uemv2.dapr.pubsub=%s" .) }}
{{- end }}
{{- with .Values.javaOptions }}
{{- $opts = append $opts . }}
{{- end }}
{{- join " " $opts }}
{{- end }}

{{/* Env entries selecting the Dapr secret store (S10) and configuration store (S11); empty when both are off. */}}
{{- define "containercontainer.daprEnv" -}}
{{- $d := .Values.dapr }}
{{- if or $d.secretStore $d.configurationStore }}
{{- if not $d.enabled }}
{{- fail "dapr.secretStore and dapr.configurationStore need dapr.enabled=true (they are read through the Dapr sidecar)" }}
{{- end }}
{{- end }}
{{- if $d.secretStore }}
- name: JF_SHARED_DAPR_SECRETS_STORE
  value: {{ $d.secretStore | quote }}
{{- with $d.secretName }}
- name: JF_SHARED_DAPR_SECRETS_NAME
  value: {{ . | quote }}
{{- end }}
{{- end }}
{{- with $d.configurationStore }}
- name: JF_SHARED_DAPR_CONFIGURATION_STORE
  value: {{ . | quote }}
{{- end }}
{{- end }}
