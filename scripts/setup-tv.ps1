<#
.SYNOPSIS
Frame Google TV Launcher — Setup and Restore Script.

.DESCRIPTION
Installs Frame, grants required permissions, disables the stock Google TV home
screen, sets Frame as the system screensaver, and optionally offers reversible
TV package cleanup (list: scripts/tv-cleanup.txt). Nothing is deleted; -Restore
re-enables everything this script changed.

Note: TV system OTA updates may re-enable the stock launcher (launcherx /
setupwraith); if that happens, simply run this script again.

.PARAMETER Target
Required. TV IP address (or IP:PORT; defaults to port 5555 when omitted).

.PARAMETER ApkPath
Optional path to the Frame APK. If omitted, looks for release APK, frame.apk,
or debug APK in that order.

.PARAMETER Restore
Re-enables the stock Google TV launcher, restores previous screensaver settings,
and re-enables any packages disabled by this script.

.PARAMETER Yes
Accepts the default answers for optional TV cleanup without prompting.

.PARAMETER SkipCleanup
Skips the optional TV cleanup step completely.

.EXAMPLE
.\scripts\setup-tv.ps1 -Target 192.168.1.50
.\scripts\setup-tv.ps1 -Target 192.168.1.50 -Yes
.\scripts\setup-tv.ps1 -Target 192.168.1.50 -SkipCleanup
.\scripts\setup-tv.ps1 -Target 192.168.1.50 -Restore
#>
param(
  [Parameter(Mandatory = $true)]
  [ValidateNotNullOrEmpty()]
  [string]$Target,
  [string]$ApkPath = "",
  [switch]$Restore,
  [switch]$Yes,
  [switch]$SkipCleanup
)

if (-not $ApkPath) {
  if (Test-Path "app/build/outputs/apk/release/app-release.apk") {
    $ApkPath = "app/build/outputs/apk/release/app-release.apk"
  } elseif (Test-Path "frame.apk") {
    $ApkPath = "frame.apk"
  } else {
    $ApkPath = "app/build/outputs/apk/debug/app-debug.apk"
  }
}

$ErrorActionPreference = "Stop"

$FramePkg = "app.frame.launcher"
$DreamComponent = "$FramePkg/app.frame.launcher.ui.screensaver.FrameDreamService"
$LauncherxPkg = "com.google.android.apps.tv.launcherx"
$SetupwraithPkg = "com.google.android.tungsten.setupwraith"
$CleanupFile = Join-Path $PSScriptRoot "tv-cleanup.txt"
$KeyPkgs = "frame_disabled_packages"
$KeySaver = "frame_prev_screensaver"

if ($Target -notmatch ":") {
  $Target = "${Target}:5555"
}

adb connect $Target | Out-Null

function Sh([string[]]$a) { (adb -s $Target shell @a) -join "`n" -replace "`r", "" }
function GSet([string]$k) { $v = (Sh @("settings", "get", "global", $k)).Trim(); if ($v -eq "null") { "" } else { $v } }

if ($Restore) {
  Write-Host "Restoring stock Google TV home screen ($Target)..."
  Sh @("pm", "enable", $SetupwraithPkg) | Out-Null
  Sh @("pm", "enable", $LauncherxPkg) | Out-Null

  $pkgs = GSet $KeyPkgs
  if ($pkgs) {
    Write-Host "Re-enabling packages disabled during cleanup..."
    foreach ($p in $pkgs.Split(",")) {
      Sh @("pm", "enable", "--user", "0", $p) | Out-Null
      Write-Host "  enabled: $p"
    }
    Sh @("settings", "delete", "global", $KeyPkgs) | Out-Null
  }

  $saver = GSet $KeySaver
  if ($saver) {
    if ($saver.Contains("|")) {
      $s = $saver.Split("|", 3)
      if ($s[0] -and $s[0] -ne "null") {
        Sh @("settings", "put", "secure", "screensaver_enabled", $s[0]) | Out-Null
      }
      if ($s.Count -ge 2 -and $s[1] -and $s[1] -ne "null") {
        Sh @("settings", "put", "secure", "screensaver_components", $s[1]) | Out-Null
      } else {
        Sh @("settings", "delete", "secure", "screensaver_components") | Out-Null
      }
      if ($s.Count -ge 3) {
        if ($s[2] -and $s[2] -ne "null") {
          Sh @("settings", "put", "secure", "screensaver_activate_on_sleep", $s[2]) | Out-Null
        } elseif ($s[2] -eq "null") {
          Sh @("settings", "delete", "secure", "screensaver_activate_on_sleep") | Out-Null
        }
      }
    } else {
      $s = $saver.Split(",")
      Sh @("settings", "put", "secure", "screensaver_enabled", $s[0]) | Out-Null
      Sh @("settings", "put", "secure", "screensaver_activate_on_sleep", $s[1]) | Out-Null
      Sh @("settings", "put", "secure", "screensaver_activate_on_dock", $s[2]) | Out-Null
    }
    Sh @("settings", "delete", "global", $KeySaver) | Out-Null
    Write-Host "Screensaver settings restored."
  }

  adb -s $Target shell monkey -p $LauncherxPkg -c android.intent.category.HOME 1 | Out-Null
  Write-Host "Done. Stock home screen is active."
  exit 0
}

if (Test-Path $ApkPath) {
  Write-Host "Installing Frame APK: $ApkPath"
  adb -s $Target install -r $ApkPath
} else {
  Write-Host "APK not found ($ApkPath); continuing with the already-installed package."
}

# Must be granted AFTER install so the first-launch permission step is skipped
Write-Host "Granting Watch Next / channel permission (READ_TV_LISTINGS)..."
adb -s $Target shell pm grant $FramePkg android.permission.READ_TV_LISTINGS
Write-Host "Granting wake detection permissions (PACKAGE_USAGE_STATS, SYSTEM_ALERT_WINDOW)..."
adb -s $Target shell appops set $FramePkg GET_USAGE_STATS allow
adb -s $Target shell appops set $FramePkg SYSTEM_ALERT_WINDOW allow

Write-Host "Disabling stock launcher and setup interceptor..."
adb -s $Target shell pm disable-user --user 0 $LauncherxPkg
adb -s $Target shell pm disable-user --user 0 $SetupwraithPkg

if (-not (GSet $KeySaver)) {
  $prevEn = (Sh @("settings", "get", "secure", "screensaver_enabled")).Trim()
  $prevComp = (Sh @("settings", "get", "secure", "screensaver_components")).Trim()
  $prevSleep = (Sh @("settings", "get", "secure", "screensaver_activate_on_sleep")).Trim()
  Sh @("settings", "put", "global", $KeySaver, "$prevEn|$prevComp|$prevSleep") | Out-Null
}
Write-Host "Configuring system screensaver..."
Sh @("settings", "put", "secure", "screensaver_components", $DreamComponent) | Out-Null
Sh @("settings", "put", "secure", "screensaver_enabled", "1") | Out-Null
Sh @("settings", "put", "secure", "screensaver_activate_on_sleep", "1") | Out-Null
Write-Host "  screensaver_components=$DreamComponent"
Write-Host "  screensaver_enabled=1"
Write-Host "  screensaver_activate_on_sleep=1 (TV timeout preserved)"

# --- Optional TV cleanup --------------------------------------------------
function Invoke-Cleanup {
  if (-not (Test-Path $CleanupFile)) { Write-Host "Cleanup list not found: $CleanupFile"; return }
  Write-Host ""
  Write-Host "Optional TV cleanup (RAM and privacy). Nothing is deleted; -Restore reverses all changes."

  $enabled = @{}
  foreach ($l in (Sh @("pm", "list", "packages", "-e")).Split("`n")) {
    if ($l -like "package:*") { $enabled[$l.Substring(8).Trim()] = $true }
  }

  $lines = Get-Content -Encoding UTF8 $CleanupFile | Where-Object { $_ -and -not $_.StartsWith("#") }
  $items = $lines | Where-Object { -not $_.StartsWith("@") } | ForEach-Object {
    $f = $_.Split("|", 3); [pscustomobject]@{ Group = $f[0]; Pkg = $f[1]; Desc = $f[2] }
  }

  $chosen = @()
  foreach ($q in ($lines | Where-Object { $_.StartsWith("@") })) {
    $f = $q.Substring(1).Split("|", 3)
    $grp = $f[0]; $def = $f[1]; $text = $f[2]
    # Skip the prompt if none of this group's packages are enabled on this TV
    if (-not ($items | Where-Object { $_.Group -eq $grp -and $enabled.ContainsKey($_.Pkg) })) { continue }
    if ($Yes) {
      $ans = $def
    } else {
      $hint = if ($def -eq "Y") { "[Y/n]" } else { "[y/N]" }
      $ans = Read-Host "  $text $hint"
      if (-not $ans) { $ans = $def }
    }
    if ($ans -match "^[Yy]") { $chosen += $grp }
  }

  if (-not $chosen) { Write-Host "  No cleanup selected."; return }

  $done = @((GSet $KeyPkgs).Split(",") | Where-Object { $_ })
  foreach ($it in $items) {
    if ($chosen -notcontains $it.Group -or -not $enabled.ContainsKey($it.Pkg)) { continue }
    $out = Sh @("pm", "disable-user", "--user", "0", $it.Pkg)
    if ($out -match "disabled-user") {
      Write-Host "  disabled: $($it.Pkg) ($($it.Desc))"
      if ($done -notcontains $it.Pkg) { $done += $it.Pkg }
    } else {
      Write-Host "  FAILED to disable: $($it.Pkg)"
    }
  }
  if ($done) { Sh @("settings", "put", "global", $KeyPkgs, ($done -join ",")) | Out-Null }
}
if (-not $SkipCleanup) { Invoke-Cleanup }

Write-Host ""
Write-Host "Starting Frame..."
adb -s $Target shell am start -n "$FramePkg/.MainActivity" | Out-Null

Write-Host "Setup complete."
Write-Host "To restore everything: .\scripts\setup-tv.ps1 -Target $Target -Restore"
