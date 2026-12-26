#define AppName "星有灵奇"
#define AppVersion "1.0.0"
[Setup]
AppName={#AppName}
AppVersion={#AppVersion}
DefaultDirName={autopf}\XingYouLingQi
DefaultGroupName={#AppName}
OutputBaseFilename=XingYouLingQi-Setup-v1.0.0
Compression=lzma2
SolidCompression=yes
PrivilegesRequired=lowest
[Tasks]
Name: "desktopicon"; Description: "桌面快捷方式"; Flags: checkedonce
Name: "autostart"; Description: "开机自启被控端"; Flags: unchecked
[Files]
Source: "..\..\dist\XingYouLingQi.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "..\..\server\relay.py"; DestDir: "{app}\server"; Flags: ignoreversion
Source: "..\..\html\index.html"; DestDir: "{app}\html"; Flags: ignoreversion
[Icons]
Name: "{group}\星有灵奇"; Filename: "{app}\XingYouLingQi.exe"
Name: "{autodesktop}\星有灵奇"; Filename: "{app}\XingYouLingQi.exe"; Tasks: desktopicon
Name: "{userstartup}\星有灵奇被控端"; Filename: "{app}\XingYouLingQi.exe"; Tasks: autostart
[Run]
Filename: "{app}\XingYouLingQi.exe"; Description: "立即打开星有灵奇"; Flags: nowait postinstall skipifsilent
