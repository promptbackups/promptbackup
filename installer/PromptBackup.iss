; PromptBackup-Setup.exe: everything PromptBackup needs, for a Windows PC that has none of it.
; Build with installer\build.ps1 (it assembles build\payload and runs ISCC with /DAppVersion and /DPayload).
;
; Installs: the app (prompt-store.war) with its own Java runtime, its own PostgreSQL 17 (127.0.0.1 only), both as
; Windows services that start with Windows; the Chrome extension folder; optionally connects Claude Code, GitHub
; Copilot (VS Code, IntelliJ), Claude Desktop, Codex CLI and Gemini CLI of the installing user. Data lives in %ProgramData%\PromptBackup and survives updates.

#ifndef AppVersion
  #define AppVersion "1.31.0"
#endif
; shown in Settings > Apps; for a signed release use the name on the code-signing certificate (build.ps1 -Publisher)
#ifndef AppPublisher
  #define AppPublisher "PromptBackup"
#endif
#ifndef Payload
  #define Payload "build\payload"
#endif
; default ports; others when these are busy (Ports page, or /APPPORT=n /DBPORT=n for silent installs)
#define DefaultAppPort "18080"
#define DefaultDbPort "18432"

[Setup]
; never change: updates and the uninstaller find an existing installation by it
AppId={{D38A3938-AEE1-430C-A84B-822E81BAC45A}
AppName=PromptBackup
AppVersion={#AppVersion}
AppVerName=PromptBackup {#AppVersion}
AppPublisher={#AppPublisher}
VersionInfoVersion={#AppVersion}
VersionInfoProductName=PromptBackup
VersionInfoCompany={#AppPublisher}
AppComments=Backs up AI chat prompts and answers, with notes and search, on this computer.
DefaultDirName={autopf}\PromptBackup
DisableProgramGroupPage=yes
; the license page: the GNU GPL v3 (a silent install accepts it); build.ps1 puts the repository's LICENSE in the
; payload as LICENSE.txt, which is also installed next to the app
LicenseFile={#Payload}\LICENSE.txt
#ifdef Sign
; build.ps1 -CertThumbprint defines the "signtool" command (ISCC /S): the setup and the uninstaller get signed
SignTool=signtool
SignedUninstaller=yes
#endif
PrivilegesRequired=admin
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0
OutputDir=dist
OutputBaseFilename=PromptBackup-Setup-{#AppVersion}
SetupIconFile={#Payload}\PromptBackup.ico
UninstallDisplayIcon={app}\PromptBackup.ico
UninstallDisplayName=PromptBackup
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
; the setup stops the PromptBackup services itself before replacing their files
CloseApplications=no
SetupLogging=yes

[Tasks]
Name: "integrations"; Description: "Connect &Claude Code, GitHub Copilot (VS Code with the Copilot CLI, IntelliJ), Claude Desktop, Codex CLI and Gemini CLI for my account, so every answer is backed up"

[Files]
Source: "{#Payload}\*"; DestDir: "{app}"; Flags: recursesubdirs createallsubdirs ignoreversion
; used before the files are copied (port checks; stopping running services during an update)
Source: "{#Payload}\scripts\remove-services.ps1"; Flags: dontcopy
Source: "{#Payload}\scripts\ports.ps1"; Flags: dontcopy

[INI]
Filename: "{app}\PromptBackup.url"; Section: "InternetShortcut"; Key: "URL"; String: "http://localhost:{code:AppPortText}/"

[Icons]
Name: "{autoprograms}\PromptBackup"; Filename: "{app}\PromptBackup.url"; IconFilename: "{app}\PromptBackup.ico"; Comment: "Open PromptBackup in your browser"
; connects the AI tools of whoever clicks it (a Microsoft Store install is silent and leaves the "integrations" task out;
; AI tools installed later need it too); scripts\connect-ai-tools.ps1 says what it did in a message box
Name: "{autoprograms}\PromptBackup - Connect AI tools"; Filename: "{sys}\WindowsPowerShell\v1.0\powershell.exe"; Parameters: "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File ""{app}\scripts\connect-ai-tools.ps1"" -Server http://localhost:{code:AppPortText}"; IconFilename: "{app}\PromptBackup.ico"; Comment: "Connect Claude Code, GitHub Copilot, Claude Desktop, Codex CLI and Gemini CLI to PromptBackup"
; lets the service (its own SID, NT SERVICE\PromptBackup) write the backup copies to the one folder chosen in Backup &
; restore, such as a folder OneDrive syncs; scripts\allow-backup-copies.ps1 asks Windows for permission (UAC) and says
; what it did in a message box
Name: "{autoprograms}\PromptBackup - Allow backup copies"; Filename: "{sys}\WindowsPowerShell\v1.0\powershell.exe"; Parameters: "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File ""{app}\scripts\allow-backup-copies.ps1"" -Server http://localhost:{code:AppPortText}"; IconFilename: "{app}\PromptBackup.ico"; Comment: "Let PromptBackup write its backup copies to the folder you chose in Backup & restore"

[Run]
Filename: "http://localhost:{code:AppPortText}/"; Description: "Open PromptBackup"; Flags: postinstall shellexec nowait skipifsilent; Check: ServicesOk
Filename: "{app}\chrome-extension"; Description: "Show the Chrome extension folder (to add it in chrome://extensions)"; Flags: postinstall shellexec nowait skipifsilent unchecked

[UninstallRun]
; --installer: only what this installation's setup added (recorded per user); settings that were there before stay
Filename: "{app}\jre\bin\java.exe"; Parameters: "-jar ""{app}\prompt-store.war"" setup integrations --remove --installer --log"; Flags: runhidden waituntilterminated; RunOnceId: "RemoveIntegrations"
Filename: "{sys}\WindowsPowerShell\v1.0\powershell.exe"; Parameters: "-NoProfile -ExecutionPolicy Bypass -File ""{app}\scripts\remove-services.ps1"" -AppDir ""{app}"""; Flags: runhidden waituntilterminated; RunOnceId: "RemoveServices"

[UninstallDelete]
Type: files; Name: "{app}\PromptBackup.url"
Type: files; Name: "{app}\chrome-extension\install-config.json"
Type: filesandordirs; Name: "{app}\service"

[Code]
var
  ServicesFailed: Boolean;
  AppPort, DbPort: Integer;
  { silent install: why the requested ports cannot be used (the setup stops with this message) }
  PortsError: String;
  PortsPage: TInputQueryWizardPage;

function AppPortText(Param: String): String;
begin
  Result := IntToStr(AppPort);
end;

{ ports.ps1 (installer\scripts; tested there) with Args; Output = the key=value lines it wrote; Result = its exit code,
  -1 when it could not be run }
function RunPorts(Args: String; var Output: TArrayOfString): Integer;
var
  ResultCode: Integer;
  OutFile: String;
begin
  OutFile := ExpandConstant('{tmp}\ports-result.txt');
  DeleteFile(OutFile);
  if not Exec(ExpandConstant('{sys}\WindowsPowerShell\v1.0\powershell.exe'), '-NoProfile -ExecutionPolicy Bypass -File "'
      + ExpandConstant('{tmp}\ports.ps1') + '" ' + Args + ' -Out "' + OutFile + '"', '', SW_HIDE, ewWaitUntilTerminated,
      ResultCode) then
    ResultCode := -1;
  if not LoadStringsFromFile(OutFile, Output) then
    SetArrayLength(Output, 0);
  Result := ResultCode;
end;

function ValueOf(const Lines: TArrayOfString; Key: String): String;
var
  I: Integer;
begin
  Result := '';
  for I := 0 to GetArrayLength(Lines) - 1 do
    if Pos(Key + '=', Lines[I]) = 1 then
    begin
      Result := Copy(Lines[I], Length(Key) + 2, Length(Lines[I]));
      exit;
    end;
end;

{ an update: ports held by programs in the earlier installation's folder are PromptBackup's own, so they count as free }
function AppDirArg: String;
begin
  Result := '';
  if WizardForm.PrevAppDir <> '' then
    Result := ' -AppDir "' + RemoveBackslashUnlessRoot(WizardForm.PrevAppDir) + '"';
end;

{ /APPPORT=n or /DBPORT=n: True and Port = n (-1 when not a number); False when not given }
function PortParam(Name: String; var Port: Integer): Boolean;
var
  Raw: String;
begin
  Raw := Trim(ExpandConstant('{param:' + Name + '|}'));
  Result := Raw <> '';
  if Result then
    Port := StrToIntDef(Raw, -1);
end;

procedure InitializeWizard;
var
  Lines: TArrayOfString;
  Explicit, Note, Error: String;
  Ask: Boolean;
begin
  ExtractTemporaryFile('ports.ps1');
  { start from /APPPORT /DBPORT, else the ports this installation used before, else the defaults }
  Explicit := '';
  if PortParam('APPPORT', AppPort) then
    Explicit := Explicit + ' -ExplicitApp'
  else
    AppPort := StrToIntDef(GetPreviousData('AppPort', ''), {#DefaultAppPort});
  if PortParam('DBPORT', DbPort) then
    Explicit := Explicit + ' -ExplicitDb'
  else
    DbPort := StrToIntDef(GetPreviousData('DbPort', ''), {#DefaultDbPort});
  Note := '';
  Error := '';
  Ask := False;
  RunPorts('-Resolve -AppPort ' + IntToStr(AppPort) + ' -DbPort ' + IntToStr(DbPort) + Explicit + AppDirArg, Lines);
  if GetArrayLength(Lines) > 0 then
  begin
    AppPort := StrToIntDef(ValueOf(Lines, 'app'), AppPort);
    DbPort := StrToIntDef(ValueOf(Lines, 'db'), DbPort);
    Note := ValueOf(Lines, 'note');
    Error := ValueOf(Lines, 'error');
    Ask := ValueOf(Lines, 'ask') = '1';
  end
  else
    { the check could not run: keep the ports; the service setup still stops with a clear message if one is taken }
    Log('Port check did not run');
  Log('Ports: app ' + IntToStr(AppPort) + ', database ' + IntToStr(DbPort) + '; ' + Note + ' ' + Error);
  if WizardSilent then
    PortsError := Error
  else if Ask then
  begin
    PortsPage := CreateInputQueryPage(wpSelectDir, 'Ports', 'Which ports should PromptBackup use?',
      Trim(Note + ' ' + Error) + ' Keep the ports below or choose others from 1024 to 65535.');
    PortsPage.Add('&PromptBackup port (the browser, Claude Code and Copilot connect to it):', False);
    PortsPage.Add('&Database port (used only inside this computer):', False);
    PortsPage.Values[0] := IntToStr(AppPort);
    PortsPage.Values[1] := IntToStr(DbPort);
  end;
end;

function NextButtonClick(CurPageID: Integer): Boolean;
var
  Lines: TArrayOfString;
  A, D: Integer;
begin
  Result := True;
  if (PortsPage = nil) or (CurPageID <> PortsPage.ID) then
    exit;
  A := StrToIntDef(Trim(PortsPage.Values[0]), 0);
  D := StrToIntDef(Trim(PortsPage.Values[1]), 0);
  if (A < 1024) or (A > 65535) or (D < 1024) or (D > 65535) then
  begin
    MsgBox('Ports are numbers from 1024 to 65535.', mbError, MB_OK);
    Result := False;
  end
  else if A = D then
  begin
    MsgBox('PromptBackup and its database need two different ports.', mbError, MB_OK);
    Result := False;
  end
  else if RunPorts('-Validate -AppPort ' + IntToStr(A) + ' -DbPort ' + IntToStr(D) + AppDirArg, Lines) = 1 then
  begin
    MsgBox(ValueOf(Lines, 'error'), mbError, MB_OK);
    Result := False;
  end
  else
  begin
    AppPort := A;
    DbPort := D;
  end;
end;

procedure RegisterPreviousData(PreviousDataKey: Integer);
begin
  SetPreviousData(PreviousDataKey, 'AppPort', IntToStr(AppPort));
  SetPreviousData(PreviousDataKey, 'DbPort', IntToStr(DbPort));
end;

function PowerShellExe: String;
begin
  Result := ExpandConstant('{sys}\WindowsPowerShell\v1.0\powershell.exe');
end;

function ServicesOk: Boolean;
begin
  Result := not ServicesFailed;
end;

{ An install that copied everything but could not start the services must not report success: a silent install (the
  Microsoft Store's) shows no finished page, so exit code 10 is how it learns (docs/store/microsoft-store.md). }
function GetCustomSetupExitCode: Integer;
begin
  Result := 0;
  if ServicesFailed then
    Result := 10;
end;

function SetupLog: String;
begin
  Result := ExpandConstant('{commonappdata}\PromptBackup\logs\setup.log');
end;

{ A PromptBackup service that is not this installation's (e.g. a developer install from the source tree) cannot be
  taken over: say so before any file is copied (setup-services.ps1 checks it again), not after an install that then
  has to be undone. }
function ForeignServiceError: String;
var
  ImagePath: String;
begin
  Result := '';
  if RegQueryStringValue(HKLM, 'SYSTEM\CurrentControlSet\Services\PromptBackup', 'ImagePath', ImagePath)
      and (Pos(Lowercase(AddBackslash(WizardDirValue) + 'service\PromptBackup.exe'), Lowercase(ImagePath)) = 0) then
    Result := 'A different PromptBackup service is already installed (' + ImagePath + ').' + #13#10#13#10
      + 'Remove it first (as administrator: sc.exe delete PromptBackup), then run this setup again. '
      + 'Nothing was changed.';
end;

{ An update: stop this installation's services so their files can be replaced. }
function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  ResultCode: Integer;
begin
  Result := PortsError;
  if Result <> '' then
    exit;
  Result := ForeignServiceError;
  if Result <> '' then
    exit;
  if DirExists(WizardDirValue) then
  begin
    ExtractTemporaryFile('remove-services.ps1');
    Exec(PowerShellExe, '-NoProfile -ExecutionPolicy Bypass -File "' + ExpandConstant('{tmp}\remove-services.ps1')
      + '" -AppDir "' + WizardDirValue + '" -StopOnly', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  end;
end;

procedure CurStepChanged(CurStep: TSetupStep);
var
  ResultCode: Integer;
begin
  if CurStep <> ssPostInstall then
    exit;
  WizardForm.StatusLabel.Caption := 'Starting the PromptBackup database and service (the first start takes a minute)...';
  if not Exec(PowerShellExe, '-NoProfile -ExecutionPolicy Bypass -File "' + ExpandConstant('{app}\scripts\setup-services.ps1')
      + '" -AppDir "' + ExpandConstant('{app}') + '" -Port ' + IntToStr(AppPort) + ' -DbPort ' + IntToStr(DbPort),
      '', SW_HIDE, ewWaitUntilTerminated, ResultCode)
    or (ResultCode <> 0) then
  begin
    ServicesFailed := True;
    Log('setup-services.ps1 failed, exit code ' + IntToStr(ResultCode));
    SuppressibleMsgBox('PromptBackup was installed, but its services could not be started.' + #13#10#13#10
      + 'Details are in ' + SetupLog + #13#10#13#10 + 'Fix the problem and run this setup again.', mbError, MB_OK, IDOK);
  end;
  if WizardIsTaskSelected('integrations') then
  begin
    WizardForm.StatusLabel.Caption := 'Connecting your AI tools...';
    if not ExecAsOriginalUser(ExpandConstant('{app}\jre\bin\java.exe'), '-jar "' + ExpandConstant('{app}\prompt-store.war')
        + '" setup integrations --server http://localhost:' + IntToStr(AppPort) + ' --installer --log', '', SW_HIDE,
        ewWaitUntilTerminated, ResultCode) or (ResultCode <> 0) then
      Log('setup integrations failed, exit code ' + IntToStr(ResultCode));
  end;
end;

procedure CurPageChanged(CurPageID: Integer);
var
  Text: String;
begin
  if CurPageID <> wpFinished then
    exit;
  if ServicesFailed then
    Text := 'PromptBackup was installed, but its services did not start. See ' + SetupLog + ', fix the problem and run this setup again.'
  else
    Text := 'PromptBackup is running at http://localhost:' + IntToStr(AppPort) + ' and starts with Windows.';
  if WizardIsTaskSelected('integrations') then
    Text := Text + #13#10#13#10 + 'Claude Code, GitHub Copilot (with VS Code, the Copilot CLI too), Claude Desktop, Codex CLI and Gemini CLI are connected where installed: restart them (VS Code: Developer: Reload Window; '
      + 'Claude Desktop: quit it from its icon by the clock). '
      + 'What was changed, and anything left to do by hand, is listed in %LOCALAPPDATA%\PromptBackup\setup-integrations.log.'
  else
    Text := Text + #13#10#13#10 + 'To connect Claude Code, GitHub Copilot, Claude Desktop, Codex CLI or Gemini CLI later, open PromptBackup - Connect AI tools from the Start menu.';
  Text := Text + #13#10#13#10 + 'Chrome: to save answers from ChatGPT, Gemini, Claude, Copilot and Perplexity, open chrome://extensions, '
    + 'switch on Developer mode, click "Load unpacked" and choose ' + ExpandConstant('{app}\chrome-extension') + '.';
  WizardForm.FinishedLabel.Caption := Text;
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
begin
  if (CurUninstallStep = usPostUninstall) and DirExists(ExpandConstant('{commonappdata}\PromptBackup')) then
    if (not UninstallSilent) and (MsgBox('Also delete your PromptBackup data (the database with all prompts and notes, '
        + 'and the backups in ' + ExpandConstant('{commonappdata}\PromptBackup') + ')?' + #13#10#13#10
        + 'Choose No to keep it: installing PromptBackup again picks it up.', mbConfirmation, MB_YESNO or MB_DEFBUTTON2) = IDYES) then
      DelTree(ExpandConstant('{commonappdata}\PromptBackup'), True, True, True);
end;
