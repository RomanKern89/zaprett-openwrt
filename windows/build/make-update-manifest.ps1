<#
.SYNOPSIS
  Makes the signed program update manifest of a built MSI: <OutDir>\windows\<channel>\update.json + update.json.sig
  (docs/BUILD-WIN.md, section 7).

.DESCRIPTION
  1. builds windows/tools/update-sign (zaprett-update-sign) in Release;
  2. "manifest": version, channel, msi_url, sha256 and size of the MSI, released_at (now, UTC), notes_url;
  3. "sign" with the private key given by -KeyPath, which must belong to the public key of the repository
     (tools/update-sign/keys/update-ed25519.pub, --expect-pub): another key stops the script;
  4. "verify" of the result with the key built into the program (or -PublicKey) and against the MSI itself.
  The output tree is the layout of the gh-pages branch: copy <OutDir>\windows into the root of gh-pages.
  The private key is only passed as a path to zaprett-update-sign; this script never reads or prints it.

  -AllowHttp: http:// URLs in the manifest, for a test server reached through the administrator's override
  HKLM\SOFTWARE\zaprett UpdateManifestBase only. Never publish such a manifest.

.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File windows/build/make-update-manifest.ps1 `
    -Msi windows\artifacts\dist\zaprett-0.1.5-x64.msi -Version 0.1.5 -KeyPath C:\keys\update-ed25519.key `
    -OutDir C:\temp\gh-pages-update
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$Msi,
    [Parameter(Mandatory = $true)][string]$Version,
    [Parameter(Mandatory = $true)][string]$KeyPath,
    [Parameter(Mandatory = $true)][string]$OutDir,
    [ValidateSet('stable', 'beta')][string]$Channel = 'stable',
    # default: the MSI asset of the GitHub release win-v<Version>
    [string]$MsiUrl = '',
    # default: the page of the GitHub release win-v<Version>
    [string]$NotesUrl = '',
    [string]$Repository = 'RomanKern89/zaprett-openwrt',
    # verify against this public key file instead of the production key built into the program (test keys)
    [string]$PublicKey = '',
    [switch]$AllowHttp
)

Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$win = [IO.Path]::GetFullPath((Join-Path $here '..'))
$tool = Join-Path $win 'tools\update-sign\Zaprett.UpdateSign\Zaprett.UpdateSign.csproj'
$repoPub = Join-Path $win 'tools\update-sign\keys\update-ed25519.pub'

function Write-Step([string]$Text) { Write-Host "[update-manifest] $Text" }

function Get-Dotnet {
    if ($env:DOTNET_EXE) { return $env:DOTNET_EXE }
    if (Test-Path -LiteralPath 'C:\dotnet10\dotnet.exe') { return 'C:\dotnet10\dotnet.exe' }
    return 'dotnet'
}

function Invoke-Checked([string]$Exe, [string[]]$Arguments) {
    Write-Step ("$Exe " + ($Arguments -join ' '))
    # Windows PowerShell 5.1 turns native stderr lines into errors; with 'Stop' a warning would abort the script.
    $ErrorActionPreference = 'Continue'
    & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Exe failed with exit code $LASTEXITCODE" }
}

if ($Version -notmatch '^\d{1,5}\.\d{1,5}\.\d{1,5}(-[0-9A-Za-z.]{1,32})?$') { throw "bad -Version '$Version' (X.Y.Z[-suffix])" }
$Msi = [IO.Path]::GetFullPath($Msi)
if (-not (Test-Path -LiteralPath $Msi -PathType Leaf)) { throw "MSI not found: $Msi" }
$KeyPath = [IO.Path]::GetFullPath($KeyPath)
if (-not (Test-Path -LiteralPath $KeyPath -PathType Leaf)) { throw "private key not found: $KeyPath" }
if (-not $MsiUrl) { $MsiUrl = "https://github.com/$Repository/releases/download/win-v$Version/" + [IO.Path]::GetFileName($Msi) }
if (-not $NotesUrl) { $NotesUrl = "https://github.com/$Repository/releases/tag/win-v$Version" }
foreach ($u in @($MsiUrl, $NotesUrl)) {
    if (-not $AllowHttp -and -not $u.StartsWith('https://')) { throw "only https:// URLs in a published manifest: $u" }
}

$dotnet = Get-Dotnet
$toolOut = Join-Path $win 'artifacts\update-sign'
Invoke-Checked $dotnet @('build', $tool, '-c', 'Release', '-nologo', '-v', 'q', '-o', $toolOut)
# run through the same dotnet: the apphost (.exe) looks for the runtime in the global install, which may lack .NET 10
$signerDll = Join-Path $toolOut 'zaprett-update-sign.dll'
if (-not (Test-Path -LiteralPath $signerDll)) { throw "not built: $signerDll" }
function Invoke-Signer([string[]]$Arguments) { Invoke-Checked $dotnet (@($signerDll) + $Arguments) }

$dest = Join-Path ([IO.Path]::GetFullPath($OutDir)) "windows\$Channel"
[void](New-Item -ItemType Directory -Force -Path $dest)
$manifest = Join-Path $dest 'update.json'
$sig = Join-Path $dest 'update.json.sig'
foreach ($f in @($manifest, $sig)) { if (Test-Path -LiteralPath $f) { Remove-Item -LiteralPath $f -Force } }

$http = @()
if ($AllowHttp) { $http = @('--allow-http', 'yes') }
$released = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ', [Globalization.CultureInfo]::InvariantCulture)
Invoke-Signer (@('manifest', '--msi', $Msi, '--version', $Version, '--channel', $Channel, '--msi-url', $MsiUrl,
    '--notes-url', $NotesUrl, '--released-at', $released, '--out', $manifest) + $http)
$expect = $repoPub
if ($PublicKey) { $expect = [IO.Path]::GetFullPath($PublicKey) }
Invoke-Signer (@('sign', '--manifest', $manifest, '--key', $KeyPath, '--expect-pub', $expect, '--out', $sig) + $http)
$verify = @('verify', '--manifest', $manifest, '--sig', $sig, '--msi', $Msi)
if ($PublicKey) { $verify += @('--pub', $expect) }
Invoke-Signer ($verify + $http)

Write-Step "done: $manifest"
Write-Step "      $sig"
Write-Step "publish: copy $([IO.Path]::GetFullPath($OutDir))\windows into the root of the gh-pages branch"
