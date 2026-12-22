#!/bin/sh
# Adds DOP Viewer to your applications menu. Nothing outside your home folder is changed.
set -e
here=$(cd "$(dirname "$0")" && pwd); to="$HOME/.local/share/dop-viewer"; menu="$HOME/.local/share/applications"
mkdir -p "$to" "$menu"; cp -R "$here/dop-viewer" "$here/icon.png" "$here/platform-tools" "$to/"
chmod +x "$to/dop-viewer" "$to/platform-tools/adb"
cat > "$menu/dop-viewer.desktop" <<D
[Desktop Entry]
Type=Application
Name=DOP Viewer
Comment=Your phone's DOP desktop in a window
Exec="$to/dop-viewer"
Icon=$to/icon.png
Categories=Utility;
D
echo "DOP Viewer is in your applications menu. To remove it, delete $to and $menu/dop-viewer.desktop"
