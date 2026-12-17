# Bindas Flasher v6.0

A complete Android-to-Android USB OTG Fastboot, FastbootD, OTA `payload.bin`, and ADB Sideload flasher inspired by LeafFlasher — rebuilt with a custom **Electric Cyan, Deep Navy & Emerald** palette.

## What's Fixed & Upgraded in v6.0
- **Reliable USB OTG Detection (`UsbConnectionHelper`):** Properly scans *all* USB interfaces (not just `interface(0)`) to detect Fastboot (`0xFF/0x42/0x03`) and ADB/Sideload (`0xFF/0x42/0x01`) modes accurately, and handles Android 14/15 `PendingIntent` permission callbacks cleanly.
- **Working File & ROM Selection:** Proper `OpenDocument` MIME types (`*/*`) with `DocumentFile` / `ContentResolver` real filename resolution and exact file size calculation — never crashes or hangs on Android 11–15 Scoped Storage.
- **Safe Foreground Service:** Handles `POST_NOTIFICATIONS` and Android 14+ foreground service restrictions gracefully without crashing the app when flashing starts.
- **Refreshed Electric Cyan & Emerald Dark UI:** Inspired by LeafFlasher's clean workflow, styled in Deep Space Navy (`#070D17`), Slate Card (`#0F172A`), Electric Cyan (`#06B6D4`), Royal Blue (`#3B82F6`), and Emerald Green (`#10B981`).
