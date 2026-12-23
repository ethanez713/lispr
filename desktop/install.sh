#!/usr/bin/env bash
# Build the Windows hotkey helper with the .NET Framework compiler that ships with Windows,
# install it under %LOCALAPPDATA%\stt_button, start it at login, and launch it now. Also installs the
# user socket through which systemd starts a dictation worker inside WSL for each take.
set -euo pipefail

REPO="$(cd "$(dirname "$0")/.." && pwd)"
MODELS="${STT_MODEL_DIR:-$HOME/models/stt_button}"
WIN=/mnt/c/Windows
CSC="$WIN/Microsoft.NET/Framework64/v4.0.30319/csc.exe"
POWERSHELL="$WIN/System32/WindowsPowerShell/v1.0/powershell.exe"

LOCALAPPDATA_WIN="$("$POWERSHELL" -NoProfile -Command '$env:LOCALAPPDATA' | tr -d '\r')"
DEST_WIN="$LOCALAPPDATA_WIN\\stt_button"
DEST="$(wslpath "$DEST_WIN")"

mkdir -p "$DEST"
cp "$REPO/desktop/SttHotkey.cs" "$DEST/"
# csc needs Windows paths, so it runs from the destination directory.
(cd "$DEST" && "$CSC" /nologo /target:winexe /out:SttHotkey.new.exe \
    /r:System.Windows.Forms.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll \
    '/r:C:\Windows\System32\WinMetadata\Windows.Media.winmd' '/r:C:\Windows\System32\WinMetadata\Windows.Foundation.winmd' \
    /r:System.Runtime.dll /r:System.Threading.Tasks.dll SttHotkey.cs)
"$WIN/System32/taskkill.exe" /IM SttHotkey.exe /F >/dev/null 2>&1 || true
# Windows keeps the old file locked until its process is gone.
for _ in 1 2 3 4 5 6 7 8 9 10; do
    mv -f "$DEST/SttHotkey.new.exe" "$DEST/SttHotkey.exe" 2>/dev/null && break
    sleep 0.3
done
[ ! -e "$DEST/SttHotkey.new.exe" ] || { echo "cannot replace $DEST/SttHotkey.exe" >&2; exit 1; }

UNIT_DIR="$HOME/.config/systemd/user"
mkdir -p "$UNIT_DIR" "$REPO/data/dictation" "$DEST/takes"
PORT="$(sed -n 's/^PORT = //p' "$REPO/stt_button/dictate.py")"
cat > "$UNIT_DIR/stt-dictate.socket" <<UNIT
[Unit]
Description=Desktop dictation takes from the Windows helper

[Socket]
ListenStream=127.0.0.1:$PORT
Accept=yes

[Install]
WantedBy=sockets.target
UNIT
cat > "$UNIT_DIR/stt-dictate@.service" <<UNIT
[Unit]
Description=One desktop dictation take
CollectMode=inactive-or-failed

[Service]
WorkingDirectory=$REPO
Environment=STT_MODEL_DIR=$MODELS
ExecStart=$REPO/.venv/bin/python -m stt_button.dictate serve
StandardInput=socket
StandardOutput=journal
StandardError=append:$REPO/data/dictation/worker.err
UNIT
systemctl --user daemon-reload
systemctl --user enable stt-dictate.socket
systemctl --user restart stt-dictate.socket

"$POWERSHELL" -NoProfile -Command "
\$link = (New-Object -ComObject WScript.Shell).CreateShortcut(\"\$env:APPDATA\\Microsoft\\Windows\\Start Menu\\Programs\\Startup\\STT Hotkey.lnk\")
\$link.TargetPath = '$DEST_WIN\\SttHotkey.exe'
\$link.Arguments = '$PORT'
\$link.Save()
Start-Process -FilePath '$DEST_WIN\\SttHotkey.exe' -ArgumentList '$PORT'
"
echo "installed $DEST_WIN\\SttHotkey.exe; Ctrl+Alt+Space toggles, Ctrl+Alt+Shift+Space cancels"
