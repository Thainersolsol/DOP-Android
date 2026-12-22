#!/bin/zsh
# Builds "DOP Viewer.app" next to this folder. Needs only Apple's command line tools and ADB.
set -e
here="${0:A:h}"; app="$here/../DOP Viewer.app"; t=$(mktemp -d)
# Some versions of the tools contain a leftover duplicate file that breaks every build. It is hidden for this build only.
extra=(); d=/Library/Developer/CommandLineTools/usr/include/swift
if [ -f $d/module.modulemap ] && [ -f $d/bridging.modulemap ]; then
  : > $t/empty; echo "{\"version\":0,\"case-sensitive\":\"false\",\"roots\":[{\"name\":\"$d\",\"type\":\"directory\",\"contents\":[{\"name\":\"module.modulemap\",\"type\":\"file\",\"external-contents\":\"$t/empty\"}]}]}" > $t/v.yaml
  extra=(-vfsoverlay $t/v.yaml -Xcc -ivfsoverlay -Xcc $t/v.yaml)
fi
mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources" $t/i.iconset
swiftc -O $extra -o "$app/Contents/MacOS/DOPViewer" "$here/main.swift" &
swiftc $extra -o $t/icon "$here/icon.swift" && $t/icon $t/i.png
for s in 16 32 128 256 512; do sips -z $s $s $t/i.png --out $t/i.iconset/icon_${s}x$s.png >/dev/null; sips -z $((s*2)) $((s*2)) $t/i.png --out $t/i.iconset/icon_${s}x$s@2x.png >/dev/null; done
iconutil -c icns $t/i.iconset -o "$app/Contents/Resources/DOP.icns"; wait
cat > "$app/Contents/Info.plist" <<P
<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict><key>CFBundleExecutable</key><string>DOPViewer</string><key>CFBundleIdentifier</key><string>app.op13.viewer</string><key>CFBundleName</key><string>DOP Viewer</string><key>CFBundleIconFile</key><string>DOP</string><key>CFBundlePackageType</key><string>APPL</string><key>CFBundleShortVersionString</key><string>1.0</string><key>CFBundleVersion</key><string>1</string><key>LSMinimumSystemVersion</key><string>13.0</string><key>NSHighResolutionCapable</key><true/></dict></plist>
P
codesign -s - --force "$app" 2>/dev/null; rm -rf $t; echo "Built: DOP Viewer.app"
