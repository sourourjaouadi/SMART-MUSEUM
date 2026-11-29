$content = Get-Content 'contracts/openapi.yaml' -Raw

# Define all endpoints found in the code
$codeEndpoints = @(
    '/api/auth/login',
    '/api/users',
    '/api/health',
    '/api/ingest/measurements',
    '/api/devices',
    '/api/devices/{deviceId}',
    '/api/things',
    '/api/things/{deviceId}',
    '/api/measurements/latest',
    '/api/measurements',
    '/api/devices/{deviceId}/approve',
    '/api/devices/{deviceId}/reject',
    '/api/devices/{deviceId}/location',
    '/api/zones',
    '/api/zones/{zoneId}'
)

Write-Host '=== OpenAPI Spec Coverage vs Code Implementation ==='
Write-Host ''

$found = 0
$missing = 0

foreach ($ep in $codeEndpoints) {
    $pattern = [regex]::Escape($ep)
    $match = $content -imatch $pattern
    if ($match) {
        Write-Host ('  [OK] ' + $ep)
        $found++
    } else {
        Write-Host ('  [MISSING] ' + $ep)
        $missing++
    }
}

Write-Host ''
Write-Host 'Total: ' $found 'found, ' $missing 'missing out of ' ($found + $missing)

# Check security schemes
Write-Host ''
Write-Host 'Security schemes:'
$hasBearer = $content -imatch 'bearerAuth'
$hasServiceToken = $content -imatch 'serviceToken'
if ($hasBearer) { Write-Host '  bearerAuth: EXISTS' } else { Write-Host '  bearerAuth: MISSING' }
if ($hasServiceToken) { Write-Host '  serviceToken: EXISTS' } else { Write-Host '  serviceToken: MISSING' }

# Check key schemas exist
Write-Host ''
Write-Host 'Key schemas:'
$schemas = @('ErrorResponse', 'Measurement', 'Device', 'Zone', 'Location')
foreach ($s in $schemas) {
    if ($content -imatch $s) { Write-Host ('  ' + $s + ': EXISTS') } else { Write-Host ('  ' + $s + ': MISSING') }
}
'@