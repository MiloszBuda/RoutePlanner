<#
.SYNOPSIS
    Downloads an OSM extract (.osm.pbf) from Geofabrik into data/osm/.

.DESCRIPTION
    Defaults to all of Poland (poland-latest.osm.pbf).
    Pass -Region podkarpackie (or any Polish voivodeship) for a smaller regional extract.
    Skips downloading if the file already exists unless -Force is passed.

.EXAMPLE
    .\infra\scripts\download-data.ps1
    .\infra\scripts\download-data.ps1 -Region podkarpackie
    .\infra\scripts\download-data.ps1 -Region poland -Force
#>
[CmdletBinding()]
param(
    [Parameter(Position = 0)]
    [string]$Region = "poland",

    [switch]$Force
)

$ErrorActionPreference = "Stop"

$RegionKey = $Region.Trim().ToLowerInvariant()
if ([string]::IsNullOrWhiteSpace($RegionKey)) {
    throw "Nazwa regionu nie może być pusta."
}

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$OsmDir = Join-Path $RepoRoot "data\osm"
$FileName = "$RegionKey-latest.osm.pbf"
$TargetFile = Join-Path $OsmDir $FileName
$TempFile = "$TargetFile.part"

if ($RegionKey -eq "poland") {
    $Url = "https://download.geofabrik.de/europe/poland-latest.osm.pbf"
} else {
    $Url = "https://download.geofabrik.de/europe/poland/$RegionKey-latest.osm.pbf"
}

if (-not (Test-Path -LiteralPath $OsmDir)) {
    New-Item -ItemType Directory -Path $OsmDir -Force | Out-Null
}

if ((Test-Path -LiteralPath $TargetFile) -and (-not $Force)) {
    $ExistingSize = (Get-Item -LiteralPath $TargetFile).Length
    if ($ExistingSize -gt 1048576) {
        $SizeMB = [Math]::Round($ExistingSize / 1MB, 2)
        Write-Host "[download-data] Plik już istnieje: $TargetFile ($SizeMB MB). Użyj -Force, aby pobrać ponownie."
        exit 0
    } else {
        Write-Warning "[download-data] Istniejący plik jest zbyt mały ($ExistingSize B) — ponawiam pobieranie."
    }
}

if (Test-Path -LiteralPath $TempFile) {
    Remove-Item -LiteralPath $TempFile -Force
}

Write-Host "[download-data] Pobieranie $Url -> $TargetFile ..."

$CurlCmd = Get-Command "curl.exe" -ErrorAction SilentlyContinue
if ($null -ne $CurlCmd) {
    & $CurlCmd.Source -fSL --retry 3 --retry-delay 2 --progress-bar -o $TempFile $Url
    if ($LASTEXITCODE -ne 0) {
        if (Test-Path -LiteralPath $TempFile) {
            Remove-Item -LiteralPath $TempFile -Force
        }
        throw "Pobieranie przez curl.exe nie powiodło się (kod wyjścia: $LASTEXITCODE)."
    }
} else {
    $ProgressPreference = "SilentlyContinue"
    Invoke-WebRequest -Uri $Url -OutFile $TempFile -UseBasicParsing
}

if (-not (Test-Path -LiteralPath $TempFile)) {
    throw "Nie znaleziono pobranego pliku tymczasowego: $TempFile"
}

$DownloadedSize = (Get-Item -LiteralPath $TempFile).Length
if ($DownloadedSize -lt 1048576) {
    Remove-Item -LiteralPath $TempFile -Force
    throw "Pobrany plik jest podejrzanie mały ($DownloadedSize B). Sprawdź nazwę regionu '$RegionKey' i połączenie z siecią."
}

Move-Item -LiteralPath $TempFile -Destination $TargetFile -Force

$FinalSizeMB = [Math]::Round($DownloadedSize / 1MB, 2)
Write-Host "[download-data] Gotowe: $TargetFile ($FinalSizeMB MB)"
