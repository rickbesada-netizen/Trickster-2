; Inno Setup script - builds TricksterSetup.exe (a normal Windows installer).
; Installs for the current user only (no admin prompt) into
; %LocalAppData%\Programs\Trickster, adds Start menu + optional desktop
; shortcut, and registers in Settings > Apps so it uninstalls like any app.
[Setup]
AppId={{7B1E3C52-5A0D-4C57-9B7A-1F2E3D4C5B6A}
AppName=Trickster - Antidetect application
AppVersion={#GetEnv("TRICKSTER_VERSION")}
AppPublisher=Trickster
DefaultDirName={localappdata}\Programs\Trickster
DefaultGroupName=Trickster
PrivilegesRequired=lowest
OutputDir=dist
OutputBaseFilename=TricksterSetup
SetupIconFile=assets\icon.ico
UninstallDisplayIcon={app}\Trickster.exe
UninstallDisplayName=Trickster - Antidetect application
Compression=lzma2
SolidCompression=yes
DisableProgramGroupPage=yes
CloseApplications=force
RestartApplications=no
WizardStyle=modern

[Tasks]
Name: "desktopicon"; Description: "Create a desktop shortcut"; Flags: checkedonce

[Files]
Source: "dist\Trickster.exe"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\Trickster"; Filename: "{app}\Trickster.exe"
Name: "{autodesktop}\Trickster"; Filename: "{app}\Trickster.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\Trickster.exe"; Description: "Open Trickster now"; Flags: nowait postinstall skipifsilent
; After a silent (automatic) update, reopen Trickster by itself.
; The detached update helper restarts Trickster after setup finishes.

[Code]
// Trickster can still be closing (or a second copy open) when the installer starts,
// so Trickster.exe can't be replaced and setup stops with "unable to close
// applications" or exit code 1. Close it first and wait until the file is free.
function FileIsFree(const Path: String): Boolean;
var
  Tmp: String;
begin
  Result := True;
  if not FileExists(Path) then Exit;
  Tmp := Path + '.trickster-check';
  Result := RenameFile(Path, Tmp);
  if Result then RenameFile(Tmp, Path);
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  Code, I: Integer;
  Exe: String;
begin
  Result := '';
  Exec(ExpandConstant('{sys}\taskkill.exe'), '/IM Trickster.exe /T /F', '', SW_HIDE, ewWaitUntilTerminated, Code);
  Exe := ExpandConstant('{app}\Trickster.exe');
  for I := 1 to 30 do
  begin
    if FileIsFree(Exe) then Exit;
    Sleep(1000);
  end;
  Result := 'Trickster is still running and could not be closed. Close it in Task Manager (Ctrl+Shift+Esc), then run the installer again.';
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
begin
  if CurUninstallStep = usPostUninstall then
  begin
    if UninstallSilent or (MsgBox('Also delete all Trickster data on this computer (profiles, saved logins, the downloaded browser)? Your cloud copy is not affected.', mbConfirmation, MB_YESNO) = IDYES) then
      DelTree(ExpandConstant('{app}'), True, True, True);
  end;
end;

[UninstallDelete]
; The downloaded browser and the log are re-creatable; profiles are kept.
Type: filesandordirs; Name: "{app}\browsers"
Type: files; Name: "{app}\trickster.log"
