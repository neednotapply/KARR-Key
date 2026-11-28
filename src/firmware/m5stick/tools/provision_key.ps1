<#
.SYNOPSIS
  Provisions a KARR research key (Customer and/or Dealer) onto the
  M5StickC Plus firmware over its USB-serial console -- without needing
  to open a terminal or type a serial command by hand.

.DESCRIPTION
  Auto-detects the M5StickC Plus's USB-serial port, reads a local JSON
  key file in the same format the Android/desktop app's own key-file
  import uses ({"Customer_Key": "<hex>", "Dealer_Key": "<hex>"}, either
  field optional), and sends it to the firmware's `KEYFILE` serial
  command (src/key_command.h/.cpp, src/key_store_naming.h/.cpp).

  SECURITY: this script never writes the key file's contents, or the
  minified command built from it, to the screen, a log, or anywhere else
  -- only the firmware's own response is shown, which (by the firmware's
  own design) never contains the key bytes either. If you're reviewing
  this script, that invariant is the one thing to check it doesn't
  regress.

.PARAMETER KeyFilePath
  Path to the JSON key file. If omitted, you'll be prompted for it.

.PARAMETER Port
  COM port to use, if you want to skip auto-detection (e.g. "COM8").

.EXAMPLE
  .\provision_key.ps1
  Prompts for everything it needs.

.EXAMPLE
  .\provision_key.ps1 -KeyFilePath "C:\Users\me\Downloads\my_keys.json"
  Still auto-detects the port.
#>

param(
    [string]$KeyFilePath,
    [string]$Port
)

$ErrorActionPreference = 'Stop'

# The M5StickC Plus's onboard USB-serial bridge enumerates as this
# VID:PID (0403:6001) on every machine this firmware has been tested on
# (see src/firmware/m5stick/PLAN.md section 11a) -- used to narrow the
# auto-detect search, not assumed unique on every possible machine (a
# second FTDI-chip device would also match, hence the manual fallback
# below rather than blindly trusting a single match). The separator
# between VID and PID differs by WHICH device node Windows reports: the
# plain USB device node uses '&' (USB\VID_0403&PID_6001\...), but the
# FTDIBUS-enumerated virtual-COM-port node -- the one that actually shows
# the "(COMn)" suffix this function needs -- uses '+' instead
# (FTDIBUS\VID_0403+PID_6001+...), confirmed by reading the real
# PNPDeviceID directly rather than assuming USB's own convention carries
# over. Matching both.
$VidPidPattern = 'VID_0403[&+]PID_6001'

function Find-CandidatePorts {
    $matches_ = Get-CimInstance Win32_PnPEntity |
        Where-Object { $_.PNPDeviceID -match $VidPidPattern -and $_.Name -match '\(COM\d+\)' }
    $ports = foreach ($device in $matches_) {
        if ($device.Name -match '\((COM\d+)\)') { $Matches[1] }
    }
    return @($ports | Select-Object -Unique)
}

function Resolve-Port {
    param([string]$Requested)

    if ($Requested) {
        return $Requested
    }

    Write-Host "Looking for the M5StickC Plus..."
    # @(...) here, not just inside Find-CandidatePorts's own return: a
    # function's pipeline output collapses a single-element array back to
    # a bare scalar when captured into a variable (confirmed by testing --
    # this bit even though Find-CandidatePorts itself already wraps its
    # own return value in @()). Without this, a single match left $found
    # as the plain string "COM8", and $found[0] below indexed its FIRST
    # CHARACTER ('C'), not the port name -- not hypothetical, this is
    # exactly the bug a real test run against real hardware hit.
    $found = @(Find-CandidatePorts)
    if ($found.Count -eq 1) {
        Write-Host "Found it on $($found[0])."
        return $found[0]
    }
    if ($found.Count -gt 1) {
        Write-Host "Found more than one matching device: $($found -join ', ')"
        return (Read-Host "Which port should I use?").Trim()
    }

    Write-Host "Couldn't auto-detect it by USB ID. Available serial ports:"
    $all = [System.IO.Ports.SerialPort]::GetPortNames() | Sort-Object
    if ($all.Count -eq 0) {
        Write-Host "  (none found -- is the device plugged in?)"
    } else {
        $all | ForEach-Object { Write-Host "  $_" }
    }
    return (Read-Host "Enter the COM port to use (e.g. COM8)").Trim()
}

# Opens a native Windows "Open File" dialog restricted to .json (with an
# "all files" fallback option), parented to a small invisible owner form
# so the dialog doesn't get lost behind the console window -- a dialog
# with no owner can otherwise pop up BEHIND whatever window launched this
# script instead of on top of it. Returns $null if the user cancels.
function Show-KeyFileDialog {
    Add-Type -AssemblyName System.Windows.Forms

    $owner = New-Object System.Windows.Forms.Form
    $owner.TopMost = $true
    $owner.ShowInTaskbar = $false
    $owner.StartPosition = 'Manual'
    $owner.Location = New-Object System.Drawing.Point(-2000, -2000)
    $owner.Show()
    $owner.Hide()

    $dialog = New-Object System.Windows.Forms.OpenFileDialog
    $dialog.Title = "Select your KARR key JSON file"
    $dialog.Filter = "JSON files (*.json)|*.json|All files (*.*)|*.*"
    $dialog.Multiselect = $false
    $dialog.CheckFileExists = $true

    try {
        $result = $dialog.ShowDialog($owner)
    } finally {
        $owner.Dispose()
    }

    if ($result -eq [System.Windows.Forms.DialogResult]::OK) {
        return $dialog.FileName
    }
    return $null
}

function Resolve-KeyFilePath {
    param([string]$Requested)

    if ($Requested) {
        return $Requested.Trim('"')
    }

    try {
        $picked = Show-KeyFileDialog
    } catch {
        # Falls back to typing a path if, for whatever reason, the
        # Windows Forms file dialog can't be shown on this machine (e.g.
        # a non-interactive/headless session) -- document, don't just
        # fail outright for a convenience feature.
        Write-Host "Could not open a file picker ($($_.Exception.Message)); falling back to typing a path."
        return (Read-Host "Path to your key JSON file").Trim('"')
    }

    if (-not $picked) {
        Write-Host "No file selected."
        return $null
    }
    return $picked
}

$Port = Resolve-Port -Requested $Port
if (-not $Port) {
    Write-Host "No port given, stopping."
    exit 1
}

$KeyFilePath = Resolve-KeyFilePath -Requested $KeyFilePath
if (-not $KeyFilePath) {
    exit 1
}
if (-not (Test-Path -LiteralPath $KeyFilePath -PathType Leaf)) {
    Write-Host "File not found: $KeyFilePath"
    exit 1
}

# Read and minify: the firmware's command parser is line-based (one
# command per newline-terminated line), but valid JSON can itself contain
# newlines -- collapsing every run of whitespace to a single space keeps
# the object's structure (braces/colons/commas/quoted strings) intact
# while making it fit on the one line the firmware's KEYFILE command
# expects. Never assigned to a variable that gets written to the screen,
# a transcript, or a log file anywhere below.
$rawJson = Get-Content -Raw -LiteralPath $KeyFilePath
$minifiedJson = ($rawJson -replace '\s+', ' ').Trim()
if (-not $minifiedJson) {
    Write-Host "That file is empty."
    exit 1
}

Write-Host "Opening $Port..."
$serial = New-Object System.IO.Ports.SerialPort(
    $Port, 115200, [System.IO.Ports.Parity]::None, 8, [System.IO.Ports.StopBits]::One)
$serial.NewLine = "`n"
$serial.ReadTimeout = 3000
$serial.WriteTimeout = 3000

try {
    $serial.Open()
} catch {
    Write-Host "Could not open ${Port}: $($_.Exception.Message)"
    Write-Host "Check that no other program (a serial monitor, another instance of this script) has the port open, and that the device is connected."
    exit 1
}

try {
    Start-Sleep -Milliseconds 300
    # Drain whatever boot/debug chatter is already buffered so an old
    # line can't be mistaken for this command's response.
    try {
        while ($true) { [void]$serial.ReadLine() }
    } catch [System.TimeoutException] {
        # Expected once the buffer is empty -- not an error.
    }

    $serial.WriteLine("KEYFILE $minifiedJson")

    # A KEYFILE line can store up to two keys (Customer and Dealer), each
    # producing its own "[key] stored ..."/"[key] rejected: ..." line --
    # read until both show up (or a rejection, or nothing more arrives).
    #
    # This console also carries the firmware's own unrelated debug
    # logging (continuous BLE scan activity in particular) interleaved
    # with the command's actual response -- confirmed by an earlier test
    # run that silently dropped the second of two expected "stored" lines
    # because a low iteration cap ran out on scan-log noise before the
    # real second line arrived. The iteration cap below is generous
    # specifically to absorb that noise; the real stopping conditions are
    # "saw 2 key-result lines" (the most a single KEYFILE line can ever
    # produce) or "saw 1 rejection" (always standalone) or "nothing more
    # arrives" (the timeout).
    $sawResponse = $false
    $keyLinesSeen = 0
    for ($i = 0; $i -lt 30 -and $keyLinesSeen -lt 2; $i++) {
        try {
            $line = $serial.ReadLine()
        } catch [System.TimeoutException] {
            break
        }
        if ($line -notmatch '^\[key\]') {
            continue  # unrelated debug/scan log line sharing this console -- ignore.
        }
        Write-Host $line
        $sawResponse = $true
        $keyLinesSeen++
        if ($line -notmatch 'stored') {
            break  # a rejection is always a single, final line.
        }
    }

    if (-not $sawResponse) {
        Write-Host "No response from the device within the timeout."
        Write-Host "Check that this is the right port and the firmware is running (try reconnecting USB and running this again)."
    }
} finally {
    $serial.Close()
}

Write-Host "Done."
