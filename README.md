# PocketDesk

Control your Windows PC from your Android phone, privately, on your own network.

A tiny, private alternative to remote-desktop apps: no accounts, no cloud servers. The phone talks straight to the PC over your Wi-Fi or hotspot, encrypted.

## Download

Get both files from the [latest release](https://github.com/retro0o0o/PocketDesk/releases/latest):

| File | What it is |
|---|---|
| `PocketDesk.exe` | PC app for Windows 10/11 (about 240 KB). Needs the free [.NET 9 Desktop Runtime](https://dotnet.microsoft.com/download/dotnet/9.0). |
| `PocketDesk.apk` | Android app (about 57 KB, Android 8.0 or newer) |

## Setup (one time)

1. **PC:** run `PocketDesk.exe`. When Windows Firewall asks, tick **Private networks** only and click **Allow**.
2. **Phone:** copy `PocketDesk.apk` to the phone and open it. Allow "install unknown apps" for your file manager when asked.
3. **Pair:** on the PC, click **Pair a new phone**. On the phone, tap **Find PCs on this network**, pick your PC, and type the 8-character code.

After that, open the phone app and tap your PC to connect.

## Using it

- **Touchpad mode** (default): drag to move the pointer, tap = click, two-finger tap = right click, hold then drag = drag, two-finger drag = scroll, pinch = zoom.
- **Touch mode**: tap exactly where you want to click, hold = right click.
- **⌨** opens the keyboard. **Ctrl / Alt / Shift / Win** stick for the next key. The bar also has Esc, Tab, arrows, Copy/Paste, Alt+Tab, Task Manager and F1–F12.
- A USB or Bluetooth keyboard plugged into the phone works too, including shortcuts like Ctrl+C.
- The remote screen opens in **landscape**. **⋮** menu: switch to portrait, picture quality (Fast / Balanced / Sharp), switch monitor, reset zoom, middle click, disconnect.
- If the Wi-Fi drops or the PC app restarts, the phone reconnects by itself. **Disconnect phone** on the PC ends the session for good.
- Tip: in landscape the keyboard covers most of the screen. Switch to portrait if you need to see more while typing.

## Same network

The phone and PC must be on the same Wi-Fi, **or** the PC must be connected to the phone's hotspot. If "Find PCs" finds nothing:
- Make sure the PC app says *Ready*.
- In Windows, set the network to **Private** (Settings → Network → your Wi-Fi → Private). A phone hotspot is often marked *Public*, and the firewall then blocks PocketDesk.
- Or use **Add a PC by IP address** with the address shown in the PC app.

## Security

- **Nothing goes through the internet.** No servers, no accounts. The PC only accepts connections from private network addresses (192.168.x.x, 10.x.x.x and so on).
- **Everything is encrypted** with TLS 1.2+ (ECDHE + AES-GCM).
- **Pairing is protected against interception.** The one-time code works only once, for 5 minutes, and only after you click Pair on the PC. Both devices prove they know the code *and* agree on the PC's certificate, so a device in the middle can't pair or listen in. The phone then pins the PC's certificate and refuses any other one.
- **Only paired phones can connect.** Each phone gets a random 256-bit key. The PC stores only its hash, and its own private key is encrypted with Windows (DPAPI). Unknown devices are refused and blocked after 5 failed tries.
- **You stay in control:** a tray notification shows when a phone connects. You can turn off "Allow my paired phone…", click **Disconnect phone**, or **Remove** a phone at any time.

## Limitations

- The lock screen and admin (UAC) prompts can't be shown or controlled. Windows protects them. Unlock the PC first.
- To control apps that run as administrator, run PocketDesk as administrator too.
- No sound and no file transfer, on purpose, to keep it small.

## Building from source

No Android Studio or Gradle needed.

- **PC** (needs the .NET 9 SDK):
  `cd pc; dotnet publish -c Release -o ..\PocketDesk-PC -p:PublishSingleFile=true --self-contained false`
- **Android** (needs a JDK and the Android SDK with `platforms;android-34` and `build-tools;34.0.0`; set `ANDROID_HOME` to the SDK folder):
  `android\build_apk.ps1`
  The first build creates a signing key in `android\keystore\`. Keep it private and keep it safe: app updates must be signed with the same key.

## License

[MIT](LICENSE)
