# PvZ Mod Launcher (fork of PvZ-Portable 0.3.3)

Status: patcher and import logic tested on a PC with mock files. The APK has NOT been built or run yet.

## Get the APK
1. Fork https://github.com/wszqkzqk/PvZ-Portable on GitHub (untick "Copy the main branch only").
2. Create a branch `mod-launcher` from tag 0.3.3, then apply the change:
   `git checkout -b mod-launcher 0.3.3 && git apply --index mod-launcher.patch && git commit -m "Mod launcher" && git push -u origin mod-launcher`
3. Open the fork's Actions tab, enable workflows, and download `pvz-mod-launcher-apk` from the finished run.
   The first run compiles all libraries and takes a while.

It installs next to the official app, so import your game data again. It is debug-signed: a build from a new
CI run may need the old one uninstalled first, which deletes its data.

## Use
1. "Game data and saves": import main.pak + properties/.
2. For exe mods, "Add original .exe / .dll files": the unmodified exe of the edition you own.
3. "Install mod (ZIP)". RAR/7z must be re-zipped first.
4. Tap the mod to play, or export it for a Windows emulator.

## Limits
- exe and dll changes never run in the native engine. Export those and use a Windows emulator.
- Mods that change only compiled/ animation or particle files do not show those changes natively.
- "Play data only" may crash if the mod's data expects its code changes.
