<#
.SYNOPSIS
  Deferred custom actions of the zaprett MSI (runs as LocalSystem through WixQuietExec, output goes to the MSI log).

.DESCRIPTION
  -Action Install    create the local group "zaprett Operators" (ARCHITECTURE-WIN §6) and add the installing user
                     (its SID from the MSI property UserSID) to it; on a first install write config.json with
                     ui.language from -Language (LANG); record the tray icon choice HKLM\SOFTWARE\zaprett\TrayAutostart
                     once (see Set-TrayChoice). Idempotent: repair and upgrade run it again.
  -Action ApplyTray  (after the old version is removed) make HKLM\...\Run\zaprett match TrayAutostart.
  -Action Warmup     (before StartServices) run "zaprett-svc.exe --warmup" once and log how long it took: the first
                     start of the new files (antivirus scan, loading) then happens here and not within the 30 s the
                     service control manager gives the service. Killed after $WarmupTimeoutSeconds s; never fails.
  -Action StartService (upgrade, after the old version is removed) start the zaprett service again when its start
                     type is Automatic and it is not running (the removal of 0.1.1 stops it), wait for Running.
  -Action Rollback   (rollback of a first install) delete the group again.
  -Action Uninstall  (real removal only, never on a major upgrade) delete the package cache of zaprett-setup.exe
                     (%CommonProgramFiles%\zaprett\Installer), stop winws.exe / winws2.exe started from our
                     folder, delete the WinDivert driver service only when its ImagePath points into our folder,
                     remove the zaprett firewall rules, delete the group and the tray autostart, and with -RemoveData 1 delete
                     C:\ProgramData\zaprett. Every step is best effort: uninstall must not fail halfway.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][ValidateSet('Install', 'Rollback', 'Uninstall', 'ApplyTray', 'Warmup', 'StartService')][string]$Action,
    [Parameter(Mandatory = $true)][string]$InstallDir,
    [string]$UserSid = '',
    [string]$DataDir = '',
    [string]$RemoveData = '',
    [string]$Language = '',
    [string]$TrayAutostart = '',
    [string]$Existing = ''
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$GroupName = 'zaprett Operators'
# New-LocalGroup allows at most 48 characters
$GroupDescription = 'May change zaprett settings and control it'
$FirewallRuleName = 'zaprett QUIC block'
$FirewallGroup = 'zaprett'
$EngineProcesses = @('winws', 'winws2')
$SettingsKey = 'HKLM:\SOFTWARE\zaprett'
$TrayChoiceName = 'TrayAutostart'
$RunKey = 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Run'
$RunName = 'zaprett'
$WarmupTimeoutSeconds = 90
$ServiceName = 'zaprett'
# the service stops within 40 s (then ends its process ~1.5 s later); a start is reported within the SCM's 30 s
$ServiceStopWaitSeconds = 45
$ServiceStartWaitSeconds = 60

# Output goes to the MSI log through WixQuietExec, which decodes it as the OEM code page and writes it back as OEM
# bytes into a log read in the ANSI code page. So the bytes are written here in the ANSI code page: the OEM round
# trip leaves them unchanged and non-ASCII paths stay readable. Characters outside the ANSI code page become \uXXXX.
$script:LogOut = [Console]::OpenStandardOutput()
$script:Ansi = [Text.Encoding]::Default
function Write-Log([string]$Text) {
    $sb = New-Object Text.StringBuilder
    foreach ($ch in ("zaprett-installer: $Text").ToCharArray()) {
        if ([int]$ch -lt 128 -or $script:Ansi.GetString($script:Ansi.GetBytes([string]$ch)) -eq [string]$ch) { [void]$sb.Append($ch) }
        else { [void]$sb.AppendFormat('\u{0:x4}', [int]$ch) }
    }
    $bytes = $script:Ansi.GetBytes($sb.ToString() + "`r`n")
    $script:LogOut.Write($bytes, 0, $bytes.Length)
    $script:LogOut.Flush()
}

# Full path without the trailing separator; '.' appended by the MSI (to keep a trailing '\' away from the quote) is removed here.
function Get-NormalPath([string]$Path) {
    return [IO.Path]::GetFullPath($Path).TrimEnd('\')
}

function Test-UnderDir([string]$Path, [string]$Dir) {
    if (-not $Path) { return $false }
    $p = $Path.Trim().Trim('"')
    if ($p.StartsWith('\??\')) { $p = $p.Substring(4) }
    if ($p -match '^\\SystemRoot\\') { $p = Join-Path $env:SystemRoot $p.Substring(12) }
    try { $p = [IO.Path]::GetFullPath($p) } catch { return $false }
    return $p.StartsWith($Dir + '\', [StringComparison]::OrdinalIgnoreCase)
}

function Invoke-Step([string]$Name, [scriptblock]$Body) {
    try { & $Body }
    catch { Write-Log "WARNING: $Name failed: $($_.Exception.Message)" }
}

function Install-Group {
    $group = Get-LocalGroup -Name $GroupName -ErrorAction SilentlyContinue
    if ($null -eq $group) {
        $group = New-LocalGroup -Name $GroupName -Description $GroupDescription
        Write-Log "created group '$GroupName' ($($group.SID))"
    }
    else {
        Write-Log "group '$GroupName' exists ($($group.SID))"
    }

    if (-not $UserSid -or $UserSid -eq 'S-1-5-18') {
        Write-Log 'no interactive installing user to add (UserSID empty or SYSTEM)'
        return
    }
    $sid = New-Object Security.Principal.SecurityIdentifier($UserSid)
    $isMember = @(Get-LocalGroupMember -Group $GroupName -ErrorAction SilentlyContinue | Where-Object { $_.SID -eq $sid }).Count -gt 0
    if ($isMember) {
        Write-Log "user $UserSid is already in '$GroupName'"
    }
    else {
        # Get-LocalGroupMember fails on groups holding orphaned SIDs, so "already a member" is not an error here
        try {
            # -Member takes the SID as a string (a SecurityIdentifier object does not bind to LocalPrincipal)
            Add-LocalGroupMember -Group $GroupName -Member $UserSid
            Write-Log "added user $UserSid to '$GroupName'"
        }
        catch [Microsoft.PowerShell.Commands.MemberExistsException] {
            Write-Log "user $UserSid is already in '$GroupName'"
        }
    }
}

function Get-InitialConfigText([string]$Lang) {
    return "{`n  `"schema`": 1,`n  `"ui`": { `"language`": `"$Lang`" }`n}`n"
}

# A first install writes ui.language (LANG: ru | en | zh-CN, ARCHITECTURE-WIN §12.2) into a NEW config.json; the
# service fills in every other key with its defaults. An existing config.json (upgrade, reinstall) is never touched.
function Write-InitialConfig([string]$Dir, [string]$Lang) {
    if (-not $Dir) { Write-Log 'no data directory given, config.json not written'; return }
    if ($Lang -notin @('ru', 'en', 'zh-CN')) {
        Write-Log "LANG '$Lang' is not ru, en or zh-CN; using ru"
        $Lang = 'ru'
    }
    $config = Join-Path $Dir 'config.json'
    if (Test-Path -LiteralPath $config) {
        Write-Log "config.json exists, language left as it is"
        return
    }
    [void](New-Item -ItemType Directory -Force -Path $Dir)
    [IO.File]::WriteAllText($config, (Get-InitialConfigText $Lang), (New-Object Text.UTF8Encoding($false)))
    Write-Log "wrote config.json with ui.language=$Lang"
}

function Get-TrayChoice {
    $v = (Get-ItemProperty -Path $SettingsKey -Name $TrayChoiceName -ErrorAction SilentlyContinue).$TrayChoiceName
    if ($null -eq $v) { return $null }
    return [int]$v
}

# Run\zaprett of THIS install: "<dir>\zaprett-ui.exe" --tray (the same text the service writes)
function Get-RunCommand([string]$Dir) {
    return '"' + (Join-Path $Dir 'zaprett-ui.exe') + '" --tray'
}

function Test-OurRunValue([string]$Dir) {
    $v = (Get-ItemProperty -Path $RunKey -Name $RunName -ErrorAction SilentlyContinue).$RunName
    if (-not $v) { return $false }
    $exe = if ($v -match '^\s*"([^"]+)"') { $Matches[1] } else { ($v -split '\s+', 2)[0] }
    return Test-UnderDir $exe $Dir
}

# The tray icon choice is recorded once and then belongs to the user (Settings, through the service). Runs before
# RemoveExistingProducts, so on an upgrade from 0.1.x (no TrayAutostart yet) Run\zaprett of the old version is
# still there and tells what the user had.
function Set-TrayChoice([string]$Dir) {
    $current = Get-TrayChoice
    if ($null -ne $current) { Write-Log "tray autostart choice kept ($current)"; return }
    if ($Existing) {
        $choice = if (Test-OurRunValue $Dir) { 1 } else { 0 }
        $from = 'the Run value of the installed version'
    }
    else {
        $choice = if ($TrayAutostart -eq '1') { 1 } else { 0 }
        $from = "TRAYAUTOSTART='$TrayAutostart'"
    }
    # never New-Item -Force on an existing registry key: it recreates the key and drops every value in it
    if (-not (Test-Path -LiteralPath $SettingsKey)) { [void](New-Item -Path $SettingsKey) }
    New-ItemProperty -Path $SettingsKey -Name $TrayChoiceName -PropertyType DWord -Value $choice -Force | Out-Null
    Write-Log "tray autostart choice recorded: $choice (from $from)"
}

function Set-TrayRunValue([string]$Dir) {
    $choice = Get-TrayChoice
    if ($null -eq $choice) { Write-Log 'no tray autostart choice recorded, Run value left alone'; return }
    if ($choice -eq 1) {
        New-ItemProperty -Path $RunKey -Name $RunName -PropertyType String -Value (Get-RunCommand $Dir) -Force | Out-Null
        Write-Log 'tray autostart on: Run value written'
    }
    else {
        Remove-TrayRunValue $Dir
    }
}

function Remove-TrayRunValue([string]$Dir) {
    if (Test-OurRunValue $Dir) {
        Remove-ItemProperty -Path $RunKey -Name $RunName -ErrorAction SilentlyContinue
        Write-Log 'tray autostart: Run value removed'
    }
    else {
        Write-Log 'tray autostart: no Run value of this install'
    }
}

function Invoke-Warmup([string]$Dir) {
    $exe = Join-Path $Dir 'zaprett-svc.exe'
    $psi = New-Object Diagnostics.ProcessStartInfo
    $psi.FileName = $exe
    $psi.Arguments = '--warmup'
    $psi.WorkingDirectory = $Dir
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $watch = [Diagnostics.Stopwatch]::StartNew()
    $p = [Diagnostics.Process]::Start($psi)
    if ($p.WaitForExit($WarmupTimeoutSeconds * 1000)) {
        Write-Log ("warmup: zaprett-svc --warmup exit code {0} in {1} s" -f $p.ExitCode,
            $watch.Elapsed.TotalSeconds.ToString('0.0', [Globalization.CultureInfo]::InvariantCulture))
    }
    else {
        try { $p.Kill() } catch { }
        Write-Log ("WARNING: warmup: zaprett-svc --warmup still running after {0} s, stopped" -f $WarmupTimeoutSeconds)
    }
}

function Start-OurService {
    $svc = Get-Service -Name $ServiceName -ErrorAction SilentlyContinue
    if ($null -eq $svc) { Write-Log "service: $ServiceName is not installed"; return }
    $mode = (Get-CimInstance -ClassName Win32_Service -Filter "Name='$ServiceName'").StartMode
    if ($svc.Status -eq 'Running') { Write-Log "service: already running (start type $mode)"; return }
    if ($mode -ne 'Auto') { Write-Log "service: $($svc.Status), start type $mode - left as it is"; return }
    if ($svc.Status -eq 'StopPending') {
        $svc.WaitForStatus('Stopped', [TimeSpan]::FromSeconds($ServiceStopWaitSeconds))
    }
    $watch = [Diagnostics.Stopwatch]::StartNew()
    if ($svc.Status -ne 'StartPending') { $svc.Start() }
    $svc.WaitForStatus('Running', [TimeSpan]::FromSeconds($ServiceStartWaitSeconds))
    Write-Log ("service: started again, Running after {0} s" -f
        $watch.Elapsed.TotalSeconds.ToString('0.0', [Globalization.CultureInfo]::InvariantCulture))
}

function Stop-Engine([string]$Dir) {
    foreach ($p in @(Get-Process -Name $EngineProcesses -ErrorAction SilentlyContinue)) {
        $path = $null
        try { $path = $p.Path } catch { $path = $null }
        if (Test-UnderDir $path $Dir) {
            Stop-Process -Id $p.Id -Force
            Wait-Process -Id $p.Id -Timeout 10 -ErrorAction SilentlyContinue
            Write-Log "stopped $($p.ProcessName) (pid $($p.Id))"
        }
        else {
            Write-Log "left $($p.ProcessName) (pid $($p.Id)) alone: not ours ($path)"
        }
    }
}

function Remove-OurWinDivert([string]$Dir) {
    $root = 'HKLM:\SYSTEM\CurrentControlSet\Services'
    foreach ($key in @(Get-ChildItem -Path $root -ErrorAction SilentlyContinue | Where-Object { $_.PSChildName -like 'WinDivert*' })) {
        $name = $key.PSChildName
        $image = (Get-ItemProperty -Path $key.PSPath -Name ImagePath -ErrorAction SilentlyContinue).ImagePath
        if (Test-UnderDir $image $Dir) {
            # WinDivert marks its own service for deletion: once no winws holds it, "sc stop" unloads the driver
            # and the service disappears without a reboot (SPIKE-M1 §8, ARCHITECTURE-WIN S-8)
            & sc.exe stop $name | Out-Null
            Start-Sleep -Milliseconds 500
            if (Test-Path -LiteralPath $key.PSPath) { & sc.exe delete $name | Out-Null }
            if (Test-Path -LiteralPath $key.PSPath) {
                Write-Log "WARNING: driver service $name ($image) is still registered; it goes away after a reboot"
            }
            else {
                Write-Log "unloaded and removed driver service $name ($image)"
            }
        }
        else {
            Write-Log "left driver service $name alone: ImagePath is not ours ($image)"
        }
    }
}

function Remove-FirewallRules {
    $rules = @(Get-NetFirewallRule -DisplayName $FirewallRuleName -ErrorAction SilentlyContinue) +
             @(Get-NetFirewallRule -Group $FirewallGroup -ErrorAction SilentlyContinue)
    $rules = @($rules | Sort-Object -Property Name -Unique)
    foreach ($r in $rules) {
        Remove-NetFirewallRule -Name $r.Name -ErrorAction SilentlyContinue
        Write-Log "removed firewall rule '$($r.DisplayName)'"
    }
    if ($rules.Count -eq 0) { Write-Log 'no zaprett firewall rules' }
}

function Remove-Group {
    if (Get-LocalGroup -Name $GroupName -ErrorAction SilentlyContinue) {
        Remove-LocalGroup -Name $GroupName
        Write-Log "deleted group '$GroupName'"
    }
}

function Remove-Data([string]$Dir) {
    $programData = Get-NormalPath $env:ProgramData
    if (-not $Dir -or $Dir -ne (Join-Path $programData 'zaprett')) {
        Write-Log "WARNING: refusing to delete data directory '$Dir' (expected $programData\zaprett)"
        return
    }
    if (Test-Path -LiteralPath $Dir) {
        Remove-Item -LiteralPath $Dir -Recurse -Force
        Write-Log "deleted $Dir"
    }
}

# zaprett-setup.exe keeps the installed package in %CommonProgramFiles%\zaprett\Installer\<version>\ (the source a
# repair takes the files from; only administrators may write there). A real removal deletes that cache.
function Remove-PackageCache {
    $common = Get-NormalPath $env:CommonProgramFiles
    $root = Join-Path $common 'zaprett'
    $cache = Join-Path $root 'Installer'
    if (Test-Path -LiteralPath $cache) {
        Remove-Item -LiteralPath $cache -Recurse -Force
        Write-Log "deleted $cache"
    }
    if ((Test-Path -LiteralPath $root) -and -not (Get-ChildItem -LiteralPath $root -Force)) {
        Remove-Item -LiteralPath $root -Force
        Write-Log "deleted $root"
    }
}

# the one-shot task the service registers to run msiexec for a program update (Zaprett.Service/Update/UpdateLauncher.cs);
# normally deleted by the service once the update has finished
function Remove-UpdateTask {
    $task = Get-ScheduledTask -TaskPath '\' -TaskName 'zaprett-update' -ErrorAction SilentlyContinue
    if ($null -eq $task) { return }
    Unregister-ScheduledTask -TaskPath '\' -TaskName 'zaprett-update' -Confirm:$false
    Write-Log 'deleted the scheduled task \zaprett-update'
}

$dir = Get-NormalPath $InstallDir
# the install folder may be chosen freely (ARCHITECTURE-WIN §12.1), so it is recognised by our service binary
if (-not (Test-Path -LiteralPath (Join-Path $dir 'zaprett-svc.exe'))) {
    Write-Log "ERROR: '$dir' does not look like a zaprett install directory (no zaprett-svc.exe)"
    exit 1
}
Write-Log "action $Action, install directory $dir"

if ($Action -eq 'Rollback') {
    # a failed first install: the group created by -Action Install goes away with it, and so does config.json if
    # it is still exactly the one Write-InitialConfig wrote (a config.json kept from an earlier install stays)
    Invoke-Step 'group' { Remove-Group }
    Invoke-Step 'config.json' {
        $config = Join-Path (Get-NormalPath $DataDir) 'config.json'
        if (Test-Path -LiteralPath $config) {
            $text = [IO.File]::ReadAllText($config)
            if (@('ru', 'en', 'zh-CN' | Where-Object { (Get-InitialConfigText $_) -ceq $text }).Count -gt 0) {
                Remove-Item -LiteralPath $config -Force
                Write-Log "removed the config.json written by this install"
            }
        }
    }
    Invoke-Step 'tray autostart' {
        Remove-TrayRunValue $dir
        Remove-ItemProperty -Path $SettingsKey -Name $TrayChoiceName -ErrorAction SilentlyContinue
    }
    exit 0
}

if ($Action -eq 'StartService') {
    Invoke-Step 'service start' { Start-OurService }
    exit 0
}

if ($Action -eq 'Warmup') {
    Invoke-Step 'warmup' { Invoke-Warmup $dir }
    exit 0
}

if ($Action -eq 'ApplyTray') {
    Invoke-Step 'tray autostart' { Set-TrayRunValue $dir }
    exit 0
}

if ($Action -eq 'Install') {
    try { Install-Group; Write-InitialConfig (Get-NormalPath $DataDir) $Language }
    catch { Write-Log "ERROR: $($_.Exception.Message)"; exit 1 }
    Invoke-Step 'tray autostart choice' { Set-TrayChoice $dir }
    exit 0
}

Invoke-Step 'stop engine' { Stop-Engine $dir }
Invoke-Step 'WinDivert service' { Remove-OurWinDivert $dir }
Invoke-Step 'firewall rules' { Remove-FirewallRules }
Invoke-Step 'group' { Remove-Group }
Invoke-Step 'tray autostart' {
    Remove-TrayRunValue $dir
    Remove-ItemProperty -Path $SettingsKey -Name $TrayChoiceName -ErrorAction SilentlyContinue
}
Invoke-Step 'package cache' { Remove-PackageCache }
Invoke-Step 'update task' { Remove-UpdateTask }
if ($RemoveData -eq '1') {
    Invoke-Step 'data directory' { Remove-Data (Get-NormalPath $DataDir) }
}
else {
    Write-Log 'data directory kept (REMOVEDATA is not 1)'
}
exit 0
