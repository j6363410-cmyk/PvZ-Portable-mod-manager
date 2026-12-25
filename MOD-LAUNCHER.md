# PvZ Mod Launcher (fork of PvZ-Portable 0.3.3)

Status: the core import, patch, extract and convert code is tested on a PC with generated files.
No real mod has been tested, and nothing has been verified on a phone.

## Get the APK
Push to the `mod-launcher` branch, then download `pvz-mod-launcher-apk` from the Actions run.
It is debug-signed. The key is kept in the Actions cache, which GitHub can drop after about a week unused;
a build with a new key only installs after uninstalling the old app, which deletes its data.

## Use
1. "Game data and saves": import main.pak + properties/.
2. For exe mods, "Add original .exe / .dll files": the unmodified exe of the edition you own.
3. "Install mod": ZIP, 7z, RAR, a bare .pak, or a bare patch.
4. Tap the mod to play it, export it for a Windows emulator, or back up its saves.

## Limits
- exe and dll changes never run in the native engine. Export those and use a Windows emulator.
- Compiled animations are converted. Compiled particle and other definitions are not.
- Password-protected archives are not supported, and some RAR features may not extract.
- "Play data only" may crash if the mod's data expects its code changes.
