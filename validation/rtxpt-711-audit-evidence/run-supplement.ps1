& (Join-Path $PSScriptRoot 'run-audit.ps1') -Only @('identity','local-scan','raw-variants','rr-gain','rr-temporal','rr-variants','native-matrix','gl-guided','gl-interoperability')
exit $LASTEXITCODE
