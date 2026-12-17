# Bindas Flasher v7.0

A native Android-to-Android USB OTG Fastboot, FastbootD, OTA `payload.bin`, and ADB Sideload flasher with automatic LeafFlasher-style partition command generation and a Material 3 adaptive **Letter B** launcher icon.

## What's New in v7.0
- **Auto Partition Command Generator (`RomArchiveStreamer` + `BatchScriptParser`):** Even if a Fastboot `rom.zip` does *not* include a `flash_all.bat` or `.sh` script, Bindas Flasher automatically scans every `.img` inside the archive, maps it to its exact partition name (`boot.img` → `fastboot flash boot`, `init_boot.img` → `fastboot flash init_boot`, etc.), orders critical bootloader/firmware images safely, and generates the runnable queue.
- **Always-Visible Flash ROM Button:** The **Fastboot ROM (.zip) Flasher** card now shows a dedicated **Flash ROM** button right alongside the selector so the action is always clear and ready.
- **Bigger, More Readable UI:** Increased card padding, button heights (`54–56.dp`), pill sizes, typography scale, and touch targets across all 4 tabs (`Home`, `Flash`, `Tools`, `Console`).
- **Material 3 Adaptive "B" Logo:** Includes native Android adaptive icon vectors (`mipmap-anydpi-v26/ic_launcher.xml`, `ic_launcher_foreground.xml`, `ic_launcher_background.xml`, and `ic_launcher_monochrome.xml`) with Material You themed-icon support out of the box—no external image resizing needed.
