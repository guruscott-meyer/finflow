{{/* The release name is the service name, e.g. "account-service". */}}
{{- define "finflow-service.name" -}}
{{- .Release.Name -}}
{{- end -}}

{{- define "finflow-service.selectorLabels" -}}
app.kubernetes.io/name: {{ include "finflow-service.name" . }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end -}}

{{- define "finflow-service.labels" -}}
{{ include "finflow-service.selectorLabels" . }}
app.kubernetes.io/part-of: finflow
app.kubernetes.io/managed-by: {{ .Release.Service }}
helm.sh/chart: {{ .Chart.Name }}-{{ .Chart.Version }}
{{- end -}}

{{- define "finflow-service.serviceAccountName" -}}
{{- if .Values.serviceAccount.create -}}
{{- include "finflow-service.name" . -}}
{{- else -}}
{{- default "default" .Values.serviceAccount.name -}}
{{- end -}}
{{- end -}}
