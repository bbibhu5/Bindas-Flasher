# Bindas Flasher v5.0

A native Android USB-OTG alternative to Windows `platform-tools` (`fastboot` & `adb sideload`) with a built-in **Payload Dumper** inspector and a clean, sectioned dark UI.

## What's New in v5.0
- **Sectioned Bottom-Navigation UI:** Organized into 4 clean tabs — **Home**, **Flash**, **Tools**, and **Console**.
- **Uniform Dark Theme:** High-contrast `#0D0F1A` / `#151829` / `#1E2238` OLED palette with consistent spacing, pill buttons, and zero theme-inversion issues.
- **ADB Sideload Engine (`AdbSideloadClient.kt`):** Stream OTA `.zip` packages over USB OTG (`sideload-host:`) directly from Recovery/Sideload mode.
- **Payload Dumper (`PayloadDumper.kt`):** Inspect `CrAU` headers (version, manifest size, metadata signature) inside any OTA `.zip` or standalone `payload.bin`, and extract `payload.bin` with one tap.
- **Full Fastboot ROM (.zip) Flasher:** Smart `flash-all.bat` & `.sh` transpiler with explicit **Wipe Userdata (-w)** and **Block Bootloader Relock** safety toggles.
- **Single Partition (.img) Flasher & Quick Control Deck:** Flash standalone images (`boot`, `init_boot`, `recovery`, `vendor_boot`, `vbmeta`, `dtbo`), switch A/B slots, reboot targets, and run raw Fastboot commands.
- **Automated GitHub Releases:** Pushing a `v*` tag (e.g., `v5.0.0`) builds with **Gradle 8.9** & **JDK 17** and attaches `app-debug.apk` automatically to the Release.
