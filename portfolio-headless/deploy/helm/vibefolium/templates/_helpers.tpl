{{- define "vibefolium.image" -}}
{{- if .image.tag -}}
{{- printf "%s:%s" .image.repository .image.tag -}}
{{- else if .image.digest -}}
{{- printf "%s@%s" .image.repository .image.digest -}}
{{- else -}}
{{- printf "%s:%s" .image.repository .appVersion -}}
{{- end -}}
{{- end -}}
