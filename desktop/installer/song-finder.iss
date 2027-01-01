; ISCC /DVersion=1.0.5 /DSourceDir=<folder made by jpackage> song-finder.iss
#define Name "Song Finder"
#define Exe "{app}\Song Finder.exe"

[Setup]
AppId={{14A0AB99-54D5-4701-BBA4-BA438F46FDB7}
AppName={#Name}
AppVersion={#Version}
AppPublisher={#Name}
VersionInfoVersion={#Version}
DefaultDirName={autopf}\{#Name}
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputBaseFilename=song-finder-setup-{#Version}
SetupIconFile=icon.ico
UninstallDisplayIcon={#Exe}
UninstallDisplayName={#Name}
WizardStyle=modern
SolidCompression=yes
CloseApplications=force
RestartApplications=no

[Languages]
Name: "de"; MessagesFile: "compiler:Languages\German.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"

; Libraries carry their version in the file name, so an update would leave the old ones behind.
[InstallDelete]
Type: filesandordirs; Name: "{app}\app"
Type: filesandordirs; Name: "{app}\runtime"

[Files]
Source: "{#SourceDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{autoprograms}\{#Name}"; Filename: "{#Exe}"
Name: "{autodesktop}\{#Name}"; Filename: "{#Exe}"; Tasks: desktopicon

[Registry]
Root: HKCU; Subkey: "Software\Classes\songfinder"; ValueType: string; ValueData: "URL:{#Name}"; Flags: uninsdeletekey
Root: HKCU; Subkey: "Software\Classes\songfinder"; ValueType: string; ValueName: "URL Protocol"; ValueData: ""
Root: HKCU; Subkey: "Software\Classes\songfinder\shell\open\command"; ValueType: string; ValueData: """{#Exe}"" ""%1"""

[Run]
Filename: "{#Exe}"; Description: "{cm:LaunchProgram,{#Name}}"; Flags: nowait postinstall skipifsilent
Filename: "{#Exe}"; Flags: nowait skipifnotsilent; Check: MayStart

; The uninstaller, unlike setup, does not close a running app and would leave its files behind.
[UninstallRun]
Filename: "{sys}\taskkill.exe"; Parameters: "/F /IM ""Song Finder.exe"""; Flags: runhidden; RunOnceId: "CloseApp"

[Code]
// The smoke test passes /NORUN=1 to prepare data before the first start.
function MayStart: Boolean;
begin
  Result := ExpandConstant('{param:NORUN|0}') = '0';
end;
