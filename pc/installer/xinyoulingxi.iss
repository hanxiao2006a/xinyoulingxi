#define AppName "心有灵犀"
#define AppVersion "1.0.1"
[Setup]
AppName={#AppName}
AppVersion={#AppVersion}
DefaultDirName={autopf}\XinYouLingXi
DefaultGroupName={#AppName}
OutputBaseFilename=XinYouLingXi-Setup-v1.0.1
Compression=lzma2
SolidCompression=yes
PrivilegesRequired=lowest
[Tasks]
Name: "desktopicon"; Description: "桌面快捷方式"; Flags: checkedonce
Name: "autostart"; Description: "开机自启被控端"; Flags: unchecked
[Files]
Source: "..\..\dist\XinYouLingXi.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "..\..\server\relay.py"; DestDir: "{app}\server"; Flags: ignoreversion
Source: "..\..\html\index.html"; DestDir: "{app}\html"; Flags: ignoreversion
[Icons]
Name: "{group}\心有灵犀"; Filename: "{app}\XinYouLingXi.exe"
Name: "{autodesktop}\心有灵犀"; Filename: "{app}\XinYouLingXi.exe"; Tasks: desktopicon
Name: "{userstartup}\心有灵犀被控端"; Filename: "{app}\XinYouLingXi.exe"; Tasks: autostart
[Run]
Filename: "{app}\XinYouLingXi.exe"; Description: "立即打开心有灵犀"; Flags: nowait postinstall skipifsilent
