<#
.SYNOPSIS
    Checks the backend's runtime dependencies against the OSV vulnerability database.

.DESCRIPTION
    Resolves the dependencies Maven would actually put on the runtime classpath, asks
    https://osv.dev which of them have known vulnerabilities, and prints one line per finding.
    Exits 1 when anything is found, so it can be used as a gate.

    OSV aggregates the GitHub Security Advisory database among others, which is the same source
    Dependabot alerts use. It needs no account and no API key; the only thing sent is the
    group:artifact:version of each dependency, all of them public packages.

    -SelfTest adds two deliberately rotten packages (log4j-core 2.14.1 and jackson-databind 2.9.8)
    to the list. A run that reports nothing for them is broken, and "no vulnerabilities" from a
    broken check is the most expensive answer there is.

.EXAMPLE
    .\scripts\check-dependencies.ps1
.EXAMPLE
    .\scripts\check-dependencies.ps1 -SelfTest
#>
[CmdletBinding()]
param(
    # Check that the script can still find a vulnerability at all, by adding two known-bad packages.
    [switch]$SelfTest
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
# Written into backend/target, which the build already throws away, rather than into the system
# temp directory: a -DoutputFile there was silently not written on this machine, with Maven still
# reporting success.
$listFile = Join-Path $repoRoot "backend/target/runtime-dependencies.txt"

Write-Host "Resolving the runtime classpath with Maven..."
$mvnw = Join-Path $repoRoot "backend\mvnw.cmd"
# "-DoutputFile=$listFile" has to be quoted. Left unquoted, PowerShell hands Maven the token with
# the variable NOT expanded, and Maven dutifully writes the list to a file called "$listFile" in the
# working directory - then exits 0. I found two such files sitting in backend/ before working this
# out, which is why the check below exists rather than trusting the exit code.
& $mvnw -q -B -f (Join-Path $repoRoot "backend\pom.xml") dependency:list `
    -DincludeScope=runtime "-DoutputFile=$listFile" -DappendOutput=false
if ($LASTEXITCODE -ne 0) { throw "mvn dependency:list failed with exit code $LASTEXITCODE" }
if (-not (Test-Path $listFile)) { throw "Maven reported success but wrote no dependency list to $listFile" }

$packages = @()
foreach ($line in Get-Content $listFile) {
    $text = $line.Trim()
    # group:artifact:packaging:version:scope, with an optional " -- module ..." suffix.
    if ($text -notmatch '^[\w.\-]+:[\w.\-]+:') { continue }
    $parts = $text.Split(' ')[0].Split(':')
    if ($parts.Count -lt 4) { continue }
    $packages += [pscustomobject]@{ name = "$($parts[0]):$($parts[1])"; version = $parts[3] }
}
if ($SelfTest) {
    $packages += [pscustomobject]@{ name = "org.apache.logging.log4j:log4j-core"; version = "2.14.1" }
    $packages += [pscustomobject]@{ name = "com.fasterxml.jackson.core:jackson-databind"; version = "2.9.8" }
}
$packages = $packages | Sort-Object name, version -Unique
Write-Host "Asking osv.dev about $($packages.Count) packages..."

$queries = foreach ($package in $packages) {
    @{ package = @{ ecosystem = "Maven"; name = $package.name }; version = $package.version }
}
$body = @{ queries = @($queries) } | ConvertTo-Json -Depth 6
$batch = Invoke-RestMethod -Method Post -Uri "https://api.osv.dev/v1/querybatch" `
    -ContentType "application/json" -Body $body

$findings = 0
$plantedFound = @{}
for ($i = 0; $i -lt $packages.Count; $i++) {
    $vulns = $batch.results[$i].vulns
    if (-not $vulns) { continue }
    foreach ($vuln in $vulns) {
        $findings++
        Write-Host "VULNERABLE  $($packages[$i].name)@$($packages[$i].version)  $($vuln.id)  https://osv.dev/$($vuln.id)"
    }
    $plantedFound[$packages[$i].name] = $true
}

if ($SelfTest) {
    # Success here is finding the two planted packages, not finding nothing. Anything else means the
    # check itself is broken, and "no vulnerabilities" from a broken check is the most expensive
    # answer there is.
    $missing = @("org.apache.logging.log4j:log4j-core", "com.fasterxml.jackson.core:jackson-databind") |
        Where-Object { -not $plantedFound.ContainsKey($_) }
    if ($missing) {
        Write-Host "SELF-TEST FAILED: nothing was reported for $($missing -join ', '), so this check cannot see a vulnerability."
        exit 1
    }
    Write-Host "SELF-TEST PASSED: both planted packages were reported, so the check can see a vulnerability."
    exit 0
}

if ($findings -eq 0) {
    Write-Host "No known vulnerabilities in $($packages.Count) runtime dependencies."
    exit 0
}
Write-Host "$findings advisory match(es) across $($packages.Count) runtime dependencies."
exit 1
