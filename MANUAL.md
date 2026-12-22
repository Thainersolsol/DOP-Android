# DOP: docking station manual

## A. One time only (do this before you go to the dock)

1. Allow Shizuku's notifications: *Settings > Apps > Shizuku > Notifications*. The pairing code is typed into a notification.
2. In *Developer options*, check that **Disable permission monitoring** is on.
3. Connect the phone to Wi-Fi and turn on *Developer options > Wireless debugging*.
4. Open **Shizuku**. Under *Start via Wireless debugging*, tap **Pairing**.
5. In *Wireless debugging*, tap **Pair device with pairing code**. Type the 6-digit code into Shizuku's notification.

You should not need to pair again unless Shizuku asks for it.

## B. After every phone restart

1. Unlock the phone and connect it to Wi-Fi.
2. Turn on *Developer options > Wireless debugging*. It can switch itself off after a restart.
3. Open **Shizuku** and tap **Start** under *Start via Wireless debugging*.
   - Check: the top of the screen says **Shizuku is running**.
4. Open **DOP**.
   - Check: **Show over other apps**, **Window control** and **Desktop is on** all have a check mark. *Window control* can take a few seconds.

## C. Connect to the dock

1. Turn on the monitor and select the input the dock is connected to.
2. Connect the dock's power, monitor, mouse and keyboard.
3. Unlock the phone and plug the dock's USB-C cable into it.
4. If the phone asks how to use the display, choose **Mirror**. DOP then covers the mirrored picture.
5. Wait up to 10 seconds. The desktop appears on the monitor and the phone shows **Touchpad**.
6. A mouse and keyboard work on the monitor by themselves. Without them, use the Touchpad screen on the phone.

## D. Check that everything works

- [ ] The monitor shows the desktop with the taskbar at the bottom
- [ ] Sliding a finger on the phone moves the pointer
- [ ] The mouse moves the same pointer, and left click opens Start
- [ ] Right-clicking a taskbar icon opens a menu
- [ ] The scroll wheel scrolls the Start menu's *All apps* list
- [ ] Typing in the Start menu search works
- [ ] An app opens in a window that can be dragged, maximized and closed
- [ ] Right-clicking the app's taskbar icon lets you snap it left or right
- [ ] The Wi-Fi and Bluetooth buttons (click the Wi-Fi icon near the clock) and the notification panel (click the clock) work
- [ ] Sound plays where you expect it (*DOP Settings > Sound*)
- [ ] *DOP Settings > Display* lists your monitor's resolutions and frame rates
- [ ] The Phone window (Win+P) shows your phone
- [ ] The Windows key, Win+E and Alt+Tab work. If the phone reacts instead, use Ctrl+Esc for Start
- [ ] File Explorer opens `\\server\share` on your network

Test the Wi-Fi button last. Turning Wi-Fi off can stop Shizuku.

## E. If something is wrong

| Problem | Try this |
|---|---|
| Monitor stays black, "No signal" | Check the monitor input and cables, and try another USB-C port on the dock. The dock must send video over USB-C (DisplayPort Alt Mode). Docks that need a DisplayLink driver will not show a picture by themselves. |
| Monitor only shows a copy of the phone | Open Shizuku: is it running? Then open DOP and wait 10 seconds. If nothing changes, unplug the dock and plug it in again. |
| *Window control* has no check mark | Force stop Shizuku in App info. Open it, check that it is running, then open DOP. Tap **Allow** if it is shown. |
| Mouse or keyboard controls the phone instead | See *DOP Settings > Mouse and touchpad > Connected*. If your device is not listed, unplug it and plug it in again. As a fallback, open DOP on the phone and tap **Open touchpad**. |
| A window has no visible buttons | Turn on *Personalize > Taskbar and windows > Clear minimize, maximize and close buttons*. |
| "Android hides the taskbar…" | Click **Close that page**. If nothing is open on the monitor, leave the protected page on the phone. |
| The desktop does not start on the monitor | Close DOP Viewer on the Mac, and set *Simulate secondary displays* in Developer options to *None*. |
| Text and icons are too small | Right-click the desktop and choose **Make everything bigger**. |
| Shizuku will not start | Check Wi-Fi, turn Wireless debugging off and on, then tap **Start** again. If it still fails, repeat the pairing in part A. |

If it still does not work, note what the monitor and the phone show, and do not restart the phone. Connect it to the Mac so the log can be read.

## Finish

Close your windows and unplug the dock. The desktop closes by itself. Apps that were open on the monitor may close too, so save your work first.

Turn Wireless debugging off when you no longer need it, especially on Wi-Fi networks you do not trust. If Shizuku stops, repeat part B.
