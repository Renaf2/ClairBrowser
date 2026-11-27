# Télécharge uBlock Origin (version officielle signée par Mozilla, publiée sur GitHub)
# et le décompresse dans app\src\main\assets\ublock\ pour l'embarquer dans Clair.
#
# Usage (PowerShell, depuis le dossier du projet) :
#   powershell -ExecutionPolicy Bypass -File .\fetch-ublock.ps1 1.76.2
param(
    [Parameter(Mandatory = $true)]
    [string]$Version
)

$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$dest = Join-Path $root 'app\src\main\assets\ublock'
$url  = "https://github.com/gorhill/uBlock/releases/download/$Version/uBlock0_$Version.firefox.signed.xpi"
# Expand-Archive n'accepte que l'extension .zip : un .xpi est une archive zip.
$tmp  = Join-Path ([IO.Path]::GetTempPath()) ("ubo_" + [guid]::NewGuid().ToString('N') + '.zip')

try {
    Write-Host "Téléchargement : $url"
    Invoke-WebRequest -Uri $url -OutFile $tmp -UseBasicParsing
    Write-Host ("SHA-256 : " + (Get-FileHash -Algorithm SHA256 $tmp).Hash)

    if (Test-Path $dest) { Remove-Item -Recurse -Force $dest }
    New-Item -ItemType Directory -Force -Path $dest | Out-Null
    Expand-Archive -Path $tmp -DestinationPath $dest -Force

    $manifest = Join-Path $dest 'manifest.json'
    if (-not (Test-Path $manifest)) { throw "manifest.json introuvable : archive inattendue" }

    # Gecko exige un identifiant pour une extension integree : on l'ajoute s'il manque.
    $text = [IO.File]::ReadAllText($manifest)
    if ($text -notmatch 'browser_specific_settings|"applications"') {
        $id = '{' + "`n" + '  "browser_specific_settings": { "gecko": { "id": "uBlock0@raymondhill.net", "strict_min_version": "115.0" } },'
        $text = ([regex]'^\s*\{').Replace($text, $id, 1)
        [IO.File]::WriteAllText($manifest, $text, (New-Object Text.UTF8Encoding $false))
        Write-Host "Identifiant uBlock0@raymondhill.net ajoute au manifeste."
    }

    Write-Host "OK : uBlock Origin $Version place dans $dest"
    Select-String -Path $manifest -Pattern '"version"' -List | ForEach-Object { $_.Line.Trim() }
}
finally {
    if (Test-Path $tmp) { Remove-Item -Force $tmp }
}
