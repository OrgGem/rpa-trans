# Run interactively on a trusted computer. Do not log or share the output.
$ErrorActionPreference = 'Stop'
$key = $env:OPENAI_API_KEY
if (!$key) {
    $secure = Read-Host 'OpenAI API key' -AsSecureString
    $key = [System.Net.NetworkCredential]::new('', $secure).Password
}
try {
    $body = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'session.json') -Raw
    $reply = Invoke-RestMethod -Method Post -TimeoutSec 20 -MaximumRedirection 0 `
        -Uri 'https://api.openai.com/v1/realtime/translations/client_secrets' `
        -ContentType 'application/json' -Headers @{Authorization = "Bearer $key"} -Body $body
    if ($reply.value -notlike 'ek_*') { throw 'Missing translation client secret' }
    $reply.value
}
finally {
    $key = $null
    $reply = $null
}
