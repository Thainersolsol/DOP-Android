# DOP: a desktop for the OnePlus 13

DOP turns a OnePlus 13 into a desktop style environment on a USB-C monitor, or in a window on a computer. It has a taskbar, Start menu, app windows, File Explorer and its own settings.

> [!WARNING]
> **Made only for the OnePlus 13 so far, and tested for only a few days.**
> It was developed and tested on one phone: a OnePlus 13 (CPH2653) with ColorOS 17 (Android 17). It has not been tested on any other phone, and a system update may break it. Expect bugs, and use it at your own risk.

## Screenshots

**The desktop**, captured through DOP Viewer

![DOP desktop with icons and taskbar](screenshots/desktop.png)

| Start menu | DOP Settings |
|---|---|
| ![Start menu with pinned apps](screenshots/start-menu.png) | ![DOP Settings open on the Display page](screenshots/dop-settings.png) |

File Explorer and DOP Settings snapped side by side (files blurred for privacy):

![Two windows snapped side by side](screenshots/snapped-windows.png)

**The app on the phone**

| Home | Devices | Settings |
|---|---|---|
| <img src="screenshots/phone-home.png" width="240" alt="Home page showing that every part of DOP works"> | <img src="screenshots/phone-devices.png" width="240" alt="Devices page with monitor, mouse, sound and battery"> | <img src="screenshots/phone-settings.png" width="240" alt="Settings page with switches and permissions"> |

## What it does

- **Desktop**: taskbar, Start menu with search, calendar, notifications, quick settings and movable icons.
- **Windows**: apps open in windows that you can drag, maximize and snap. Includes snap layouts, snap assist, Task view and Alt+Tab.
- **File Explorer**: tabs, search, drag and drop, undo, Recycle Bin, ZIP, and network shares (SMB 2 and 3).
- **DOP Settings**: display, sound, mouse, keyboard shortcuts, date and time, Start menu, apps and a task manager.
- **Phone window**: see and use the phone's own screen from the desktop.
- **Personalization**: themes, backgrounds, colors, screen saver, taskbar side, icon shape and size.
- **Mouse and keyboard**: they control the monitor while the phone stays free. Without them, the phone becomes a touchpad.
- **DOP Viewer**: shows the desktop in a window on a Mac, Windows or Linux computer over USB.

## What you need

- A OnePlus 13 with ColorOS 17.
- [Shizuku](https://shizuku.rikka.app/), which gives DOP the rights to control windows. Root is not needed.
- A USB-C monitor or dock with DisplayPort Alt Mode, or a computer with DOP Viewer.

## Install

1. Copy [`DOP.apk`](DOP.apk) to the phone and install it.
2. Install Shizuku and allow its notifications, because the pairing code is entered there.
3. In *Settings > Developer options*, turn on **Disable permission monitoring**, then restart Shizuku. ColorOS otherwise stops Shizuku from granting access.
4. In Shizuku, choose *Start via Wireless debugging* and follow its steps. Start it again after every phone restart.
5. Open DOP and tap **Allow** under *Window control*.
6. Connect the monitor. The desktop starts by itself.

**Disable permission monitoring** lets every tool that uses ADB or Shizuku grant permissions, so only allow apps you trust. Turn Wireless debugging off when you don't need it.

[MANUAL.md](MANUAL.md) has the full docking station guide, a checklist and help with problems.

## Changes so far

### 1.8
- Choice of three Start button logos.

### 1.7
- Snap assist, snap layouts (Win+Z) and snapping at screen edges and corners.
- Window previews in Task view.
- Faster window buttons, and the screen no longer darkens when a window opens.
- DOP Viewer for Windows and Linux.

### 1.6
- New Start menu: apps can be rearranged, with a letter index and a choice of columns and rows.
- Calendar, and date and time settings.
- Hotspot and Do Not Disturb buttons.
- Task manager with temperatures, processor and memory.
- Redesigned phone app in Material 3 style, with Home, Devices, Tasks and Settings.
- Window button symbols turn black or white to stay readable.

### 1.5
- DOP Settings app.
- Phone window (Win+P) and DOP's own App info page.
- The mouse and keyboard control the monitor directly, whatever the phone shows.
- Choice of sound output, monitor resolution and frame rate.

### 1.4
- Clear symbols over ColorOS's faint window buttons.
- Desktop icons can be moved and sorted by name.
- Alt+Tab fix, and a message when an app is unpinned.

### 1.3
- Android's own title bars replaced DOP's, which lagged.
- Status icons in the taskbar, and round icons.

### 1.2
- File Explorer and personalization.
- DOP's own title bars, removed again in 1.3.

Earlier versions were not saved, so their changes are not listed.

## Known limits

- Tested on one OnePlus 13 only.
- The Windows and Linux viewers have never been run on a real Windows or Linux computer.
- Only one desktop runs at a time: a monitor or a viewer window.
- Shizuku must be started again after every phone restart.
- Android hides the taskbar while a protected page, such as Developer options, is open.
- Apps that block screen capture, such as banking apps, are black in the Phone window.
- Android does not let any app open `Android/data` and `Android/obb`.
- Deleting on USB drives and network shares is permanent.

## Privacy

- DOP has no ads, accounts or analytics, and there is no DOP server.
- It uses the network for the shares you open in File Explorer.
- Saved network passwords are encrypted with a key kept in the phone's secure hardware.
- DOP asks for wide access: all files, notifications, showing over other apps, and window control through Shizuku. The source code is here so you can check how it is used.

## Shortcuts

| Keys | Action |
|---|---|
| Win or Ctrl+Esc | Start |
| Win+E | File Explorer |
| Win+I | DOP Settings |
| Win+D | Show the desktop |
| Win+P | Phone window |
| Win+Tab / Alt+Tab | Task view / switch windows |
| Win+arrows / Win+Z | Snap / snap layouts |
| Win+1 to 9 | Open a taskbar app |
| Win+L | Lock |
| Alt+F4 / F11 | Close / full screen |

Shortcuts can be changed in *DOP Settings > Keyboard and shortcuts*.

## How it works

Android 17 makes monitors mirror the OnePlus 13, and ColorOS blocks the setting that would change that. DOP covers the monitor with its own virtual screen, which can run normal app windows. Shizuku supplies the rights for this.

## Build it yourself

**Android app**: JDK 17, Android SDK platform 35 and Gradle 8.11.1. Set `ANDROID_HOME` to your SDK folder, then:

```bash
cd desktop-app && gradle :app:assembleRelease
```

The build is signed with your own computer's debug key. Android won't install it over the supplied `DOP.apk`, so uninstall that first.

**Mac viewer**: Apple's command line tools and ADB, then `mac-viewer/build.sh`.

**Windows and Linux viewers**: Go 1.21 or later, then `pc-viewer/build.sh`. Put Google's [platform-tools](https://developer.android.com/tools/releases/platform-tools) folder next to the finished program.

| Folder | Contents |
|---|---|
| `desktop-app` | The Android app (Kotlin) |
| `mac-viewer` | DOP Viewer for Mac (Swift) |
| `pc-viewer` | DOP Viewer for Windows and Linux (Go) |
| `start-helper.sh` | Starts window control over USB without Shizuku |

## License and libraries

DOP is open source under the [MIT license](LICENSE).

It includes the Shizuku API, smbj, Bouncy Castle, mbassador, asn-one, SLF4J and AndroidX Annotation. Each keeps its own license.

DOP is an independent project. It is not connected to OnePlus, Microsoft, Samsung or Google.
