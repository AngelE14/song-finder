# Installs, uses, updates and uninstalls the app on a CI machine. Writes smoke/result.txt and smoke/*.jpg.
param([Parameter(Mandatory)][string]$Setup)
$ErrorActionPreference = 'Stop'
$smoke = (New-Item smoke -ItemType Directory -Force).FullName
$app = "$env:LOCALAPPDATA\Programs\Song Finder"
$exe = "$app\Song Finder.exe"
$data = "$env:LOCALAPPDATA\SongFinder"
$env:SMOKE_DB = "$data\songfinder.db"
$scheme = 'HKCU:\Software\Classes\songfinder'
$failed = 0

Add-Type -AssemblyName System.Drawing
Add-Type -Namespace Native -Name Window -MemberDefinition @'
public struct Rect { public int Left, Top, Right, Bottom; }
[DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr window, IntPtr after, int x, int y, int width, int height, uint flags);
[DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr window, out Rect rect);
[DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y);
[DllImport("user32.dll")] public static extern void mouse_event(uint flags, int x, int y, uint data, UIntPtr extra);
'@

function Write-Result([string]$text) {
    Write-Host $text
    Add-Content "$smoke\result.txt" $text
}

function Step([string]$name, [scriptblock]$body) {
    try { & $body; Write-Result "OK    $name" } catch { $script:failed++; Write-Result "FAIL  ${name}: $_" }
}

function Assert($condition, [string]$message) { if (-not $condition) { throw $message } }

function Wait-Until([int]$seconds, [string]$message, [scriptblock]$condition) {
    $end = (Get-Date).AddSeconds($seconds)
    while (-not ($result = & $condition)) {
        if ((Get-Date) -gt $end) { throw $message }
        Start-Sleep 1
    }
    $result
}

# Not Start-Process -Wait: that would also wait for the app the installer starts.
function Invoke-Program([string]$file, [int]$seconds, [string[]]$arguments) {
    $process = Start-Process $file $arguments -PassThru
    $null = $process.Handle # without it ExitCode stays empty
    if (-not $process.WaitForExit($seconds * 1000)) { $process.Kill(); throw "still running after $seconds s" }
    Assert ($process.ExitCode -eq 0) "exit code $($process.ExitCode)"
}

function Install([string]$log, [string[]]$more = @()) {
    try { Invoke-Program $Setup 240 (@('/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', "/LOG=`"$smoke\$log`"") + $more) }
    catch { throw "$_`n$((Get-Content "$smoke\$log" -Tail 15 -ErrorAction Ignore) -join "`n")" }
}

# jpackage starts two processes with the same name; the one with the window is the app itself.
function Wait-Window([int]$oldId) {
    Wait-Until 90 'no window' { Get-Process 'Song Finder' -ErrorAction Ignore | Where-Object { $_.MainWindowHandle -ne 0 -and $_.Id -ne $oldId } | Select-Object -First 1 }
}

function Get-ShownCount { [int](python -c "import os, sqlite3; print(sqlite3.connect(os.environ['SMOKE_DB']).execute('SELECT count(*) FROM shown').fetchone()[0])") }

function Get-WindowRect {
    $window = $script:process.MainWindowHandle
    # Always on top at 0,0: Windows does not let a background script bring another window to the front.
    $null = [Native.Window]::SetWindowPos($window, [IntPtr](-1), 0, 0, 0, 0, 0x41)
    Start-Sleep 1
    $rect = New-Object Native.Window+Rect
    Assert ([Native.Window]::GetWindowRect($window, [ref]$rect)) 'window is gone'
    $rect
}

function Save-Shot([string]$name) {
    $rect = Get-WindowRect
    $full = [Drawing.Bitmap]::new($rect.Right - $rect.Left, $rect.Bottom - $rect.Top)
    [Drawing.Graphics]::FromImage($full).CopyFromScreen($rect.Left, $rect.Top, 0, 0, $full.Size)
    $small = [Drawing.Bitmap]::new($full, 900, [int](900 * $full.Height / $full.Width))
    $jpeg = [Drawing.Imaging.ImageCodecInfo]::GetImageEncoders() | Where-Object MimeType -eq 'image/jpeg'
    # The workflow reports the picture as three annotations of 45000 base64 characters.
    foreach ($quality in 60, 45, 30, 15) {
        $options = [Drawing.Imaging.EncoderParameters]::new(1)
        $options.Param[0] = [Drawing.Imaging.EncoderParameter]::new([Drawing.Imaging.Encoder]::Quality, [long]$quality)
        $small.Save("$smoke\$name.jpg", $jpeg, $options)
        if ((Get-Item "$smoke\$name.jpg").Length -le 101000) { break }
    }
}

# The default screen of the CI machine is smaller than the window.
powershell -NoProfile -Command 'Set-DisplayResolution -Width 1280 -Height 1024 -Force' *> $null

Step 'install' {
    Install install.log '/NORUN=1'
    foreach ($file in $exe, "$app\app\desktop.jar", "$app\runtime\bin\server\jvm.dll", "$env:APPDATA\Microsoft\Windows\Start Menu\Programs\Song Finder.lnk", "$([Environment]::GetFolderPath('Desktop'))\Song Finder.lnk") {
        Assert (Test-Path $file) "$file is missing"
    }
    $command = (Get-Item "$scheme\shell\open\command").GetValue('')
    Assert ($command -eq "`"$exe`" `"%1`"") "scheme opens $command"
    Assert (-not (Get-Process 'Song Finder' -ErrorAction Ignore)) 'app started despite /NORUN'
}

Step 'prepare data' {
    $null = New-Item $data -ItemType Directory -Force
    @'
import json, os, sqlite3, time
db = sqlite3.connect(os.environ["SMOKE_DB"])
db.executescript("""
CREATE TABLE feedback (id INTEGER PRIMARY KEY, track_key TEXT NOT NULL, origin TEXT NOT NULL, reaction TEXT NOT NULL, at_ms INTEGER NOT NULL, json TEXT NOT NULL);
CREATE INDEX feedback_key ON feedback(track_key, origin);
CREATE INDEX feedback_origin ON feedback(origin);
CREATE INDEX feedback_time ON feedback(at_ms);
CREATE TABLE shown (track_key TEXT PRIMARY KEY, at_ms INTEGER NOT NULL) WITHOUT ROWID;
CREATE TABLE kv (key TEXT PRIMARY KEY, value TEXT NOT NULL, at_ms INTEGER NOT NULL);
PRAGMA user_version = 1;
""")
seeds = {"artists": [{"id": "deezer:27", "name": "Daft Punk"}, {"id": "deezer:564", "name": "Rihanna"}], "genres": ["electronic", "pop"]}
now = int(time.time() * 1000)
db.executemany("INSERT INTO kv VALUES (?, ?, ?)", [("set.onboarded", "yes", now), ("set.seeds", json.dumps(seeds), now)])
db.commit()
'@ | python -
    Assert ($LASTEXITCODE -eq 0) 'python failed'
}

Step 'start' {
    Start-Process $exe
    $script:process = Wait-Window 0
}
Step 'recommendations' {
    Wait-Until 300 'none after 300 s' { (Get-ShownCount) -gt 0 }
    Start-Sleep 5 # covers
}
Step 'picture of home' { Save-Shot home }
Step 'finder' {
    $before = Get-ShownCount
    $rect = Get-WindowRect
    # Second of four items, each about 73 high, centred in the content below the 31 high title bar.
    $null = [Native.Window]::SetCursorPos($rect.Left + 56, $rect.Top + 31 + ($rect.Bottom - $rect.Top - 39) / 2 - 36)
    [Native.Window]::mouse_event(2, 0, 0, 0, [UIntPtr]::Zero)
    Start-Sleep -Milliseconds 100
    [Native.Window]::mouse_event(4, 0, 0, 0, [UIntPtr]::Zero)
    Wait-Until 240 'no song after 240 s' { (Get-ShownCount) -gt $before }
    Start-Sleep 5
}
Step 'picture of finder' { Save-Shot finder }
Step 'second start hands its link over' {
    Invoke-Program $exe 15 'songfinder://spotify-callback?state=x&code=y'
    Start-Sleep 2
    Assert (Get-Process -Id $script:process.Id -ErrorAction Ignore) 'first app is gone'
}
Step 'update while running' {
    $old = $script:process.Id
    Install update.log
    Assert (-not (Get-Process -Id $old -ErrorAction Ignore)) 'old app still runs'
    $script:process = Wait-Window $old
    Start-Sleep 5
    Assert (Get-Process -Id $script:process.Id -ErrorAction Ignore) 'new app died'
    Assert ((Get-ShownCount) -gt 0) 'data is lost'
}
Step 'no errors in app.log' {
    # No file means nothing went wrong.
    Assert (-not (Test-Path "$data\app.log") -or -not (Select-String '\w(Exception|Error)\b' "$data\app.log")) 'see below'
}
Step 'uninstall while running' {
    Invoke-Program "$app\unins000.exe" 120 '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART'
    $null = Wait-Until 20 "left over: $app" { -not (Test-Path $app) }
    Assert (-not (Test-Path $scheme)) 'scheme is still registered'
    Assert (Test-Path $env:SMOKE_DB) 'data is lost'
}

# A left-over app would keep the CI step open.
Get-Process 'Song Finder' -ErrorAction Ignore | Stop-Process -Force
if (Test-Path "$data\app.log") {
    Write-Result "--- app.log"
    Get-Content "$data\app.log" -Tail 80 | ForEach-Object { Write-Result $_ }
}
exit [int]($failed -gt 0)
