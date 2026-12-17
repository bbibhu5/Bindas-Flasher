# Bindas Flasher

**Bindas Flasher** is a native Android-to-Android USB OTG flashing utility for **Fastboot**, **FastbootD**, **ADB Sideload**, and **OTA `payload.bin`** inspection & extraction. Designed for Android 8.0 through **Android 17** with adaptive Light & Dark theming and a floating capsule navigation dock.

## Key Features

- **Real USB OTG Detection:** Scans all USB interfaces to detect **Fastboot** (`0xFF/0x42/0x03`) and **ADB / Sideload** (`0xFF/0x42/0x01`) modes, with a live status indicator dot and target device telemetry (`DEVICE`, `SLOT`, `ARB`, `STATE`).
- **2x4 Quick Control Deck:** One-tap grid for `Reboot`, `Fastbootd`, `Bootloader`, `Recovery`, `Slot A`, `Slot B`, `Getvar All`, and `Unlock Info`.
- **Fastboot ROM (`.zip`) Flasher:**
  - Streams `.img` files directly from ROM archives without manual unzipping.
  - Supports official **`flash_all.bat` / `.sh`** scripts **and** **Auto-Generated Commands** (firmware-first safe ordering) when no script is included.
  - Includes a **ROM Images Preview**, **Target Slot** selector (`Auto`, `Slot A`, `Slot B`, `A & B`), **`Wipe Userdata (-w)`** toggle, and **`Block Bootloader Relock`** safety toggle.
- **Single Partition (`.img`) Flasher:**
  - Supports A/B, Dynamic/Super, Qualcomm, MediaTek, and custom OEM partitions—plus an editable **Target Partition Name** field.
  - Automatically matches the partition name when you pick an `.img` file.
- **Dedicated Payload Dumper (`Payload` Tab):**
  - Inspects `CrAU` header metadata (magic, format version, manifest size, signature size) for both OTA `.zip` files and standalone `payload.bin`.
  - Dual-engine writer saves extracted `payload.bin` directly to **`Download/BindasPayloads/`** (using **Direct Write** when *All Files Access* is granted, or **`MediaStore.Downloads`** with no permission needed).
- **ADB Sideload (`Tools` Tab):** Stream OTA `.zip` updates directly to a target device booted into Recovery -> *Apply update from ADB*.
- **Command Runner & Console (`Console` Tab):**
  - Run custom Fastboot commands directly over USB OTG.
  - Built-in **`Pick .img`** and **`Pick OTA`** buttons auto-fill the exact `flash <partition> <file>` or `adb sideload <file>` command.
  - Export or clear live telemetry logs in one tap.

## How to Use Bindas Flasher

### 1. Prepare Your Devices
1. **Host Phone:** Install the latest `app-debug.apk` from **Releases** and allow **Notifications** under *Settings -> Apps -> Bindas Flasher -> Permissions*.
2. **Target Phone:** Boot into **Fastboot mode** (`Power + Volume Down`) or **Recovery -> Apply update from ADB** (for sideloading).
3. **Cable:** Connect both phones using a **data-capable** USB-C to USB-C cable (or USB-C OTG adapter + data cable).

### 2. Connect & Verify USB OTG
1. Open **Bindas Flasher** on the **Home** tab.
2. Tap the **USB icon** in the top-right corner of the header card and tap **OK** on Android's USB permission prompt.
3. The status dot turns **green** (`CONNECTED • FASTBOOT` or `CONNECTED • ADB / SIDELOAD`), and the telemetry pills populate with your device's codename, active slot, ARB index, and bootloader state.

### 3. Flash a Fastboot ROM (`.zip`)
1. Go to the **Flash** tab and tap **Select ROM**.
2. Choose your Fastboot ROM `.zip` file.
3. Pick either the ROM's built-in script (`flash_all.bat` / `.sh`) or **Auto Commands**.
4. Review the **ROM Images Preview** and **Generated Queue**.
5. Choose your **Target Slot** (`Auto`, `Slot A`, `Slot B`, or `A & B`) and toggle **Wipe Userdata (-w)** only if you want a clean flash. Keep **Block Bootloader Relock** enabled to avoid accidental relocking.
6. Tap **Flash ROM** and keep the cable firmly connected until the progress bar finishes.

### 4. Flash a Single Partition (`.img`)
1. In the **Flash** tab, scroll to **Single Partition (`.img`) Flasher**.
2. Tap **Select `.img` file** (e.g., `boot.img`, `init_boot.img`, `recovery.img`, `vendor_boot.img`). The app automatically matches the partition chip.
3. Tap a different partition chip or type a custom partition name in the text box if needed.
4. Tap **Flash**.

### 5. Inspect & Extract `payload.bin`
1. Open the **Payload** tab.
2. *(Optional)* Tap **Grant All Files Access** if you want direct file writes into `Download/BindasPayloads/`.
3. Tap **Pick OTA / `.bin`** and select your OTA `.zip` or `payload.bin`.
4. View the verified `CrAU` metadata, then tap **Extract** (for OTA `.zip` archives) to save `<rom-name>_payload.bin` into **`Download/BindasPayloads/`** in your phone's Files app.

### 6. ADB Sideload an OTA `.zip`
1. Boot the target phone into **Recovery -> Apply update -> Apply from ADB**.
2. Open the **Tools** tab in Bindas Flasher.
3. Tap **Select OTA `.zip`**, then tap **Sideload**.

### 7. Run Custom Commands in Console
1. Open the **Console** tab.
2. Type any Fastboot command (e.g., `getvar:all`, `reboot-fastboot`, `set_active:a`) and tap **Run**.
3. Or use **`Pick .img`** / **`Pick OTA`** to auto-fill a flash or sideload command with your selected file.
4. Tap **Export** to share your telemetry log for troubleshooting.

## Building From Source

This repository includes an automated GitHub Actions workflow (`.github/workflows/build_apk.yml`) powered by:
- **Gradle:** `8.9`
- **Android Gradle Plugin (AGP):** `8.7.2`
- **JDK:** `17` (Temurin)
- **Kotlin / Compose:** `2.0.21` / Compose BOM `2024.11.00`

Whenever a version tag (`v*`) is pushed to GitHub, **Actions** automatically compiles the APK and publishes **`app-debug.apk`** under **Releases**.
