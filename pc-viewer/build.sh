#!/bin/zsh
# Builds DOP Viewer for Windows and Linux into "../DOP Viewer for PC". Needs Go 1.21 or later (go.dev).
# Put Google's platform-tools for each system in the finished folders; build.sh leaves them alone.
set -e; cd "${0:A:h}"; out="$PWD/../DOP Viewer for PC"; go=${GO:-go}
mkdir -p "$out/Windows" "$out/Linux"
CGO_ENABLED=0 GOOS=windows GOARCH=amd64 $go build -trimpath -ldflags "-s -w -H windowsgui" -o "$out/Windows/DOP Viewer.exe" .
CGO_ENABLED=0 GOOS=linux GOARCH=amd64 $go build -trimpath -ldflags "-s -w" -o "$out/Linux/dop-viewer" .
cp READ-ME.txt "$out/Windows/READ ME.txt"; cp READ-ME.txt "$out/Linux/READ ME.txt"; cp icon.png install-linux.sh "$out/Linux/"; chmod +x "$out/Linux/dop-viewer" "$out/Linux/install-linux.sh"; echo "Built: DOP Viewer for PC"
