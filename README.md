# Bindas Flasher

**Bindas Flasher** is a native Android-to-Android USB OTG flashing utility for **Fastboot**, **FastbootD**, **ADB Sideload**, and native **`payload.bin` `.img` extraction**. Designed for Android 8.0 through **Android 17** with adaptive Light & Dark theming, a frosted-glass translucent UI, smooth spring animations, and a floating capsule navigation dock.

---

## Navigation & App Functions

Bindas Flasher is organized into **6 dedicated tabs** in the bottom floating dock:

### 1. Home
- **Live USB OTG Status Card:** Displays a glowing status dot (amber when awaiting OTG, green when connected), protocol mode (`FASTBOOT` or `ADB / SIDELOAD`), and real-time target telemetry pills (`DEVICE`, `SLOT`, `ARB`, `STATE`).
- **One-Tap USB Scanner:** Tap the USB icon in the top-right corner of the status card to scan for connected devices and request Android USB permissions.
- **Quick File Pickers:** Launch file pickers directly from the Home screen for **ROM `.zip`**, **`.img`**, **Payload**, and **Sideload**, automatically jumping to the right tab.
- **Workspace Shortcuts:** Quick navigation buttons for **Flash**, **Payload**, **Tools**, and **Console**.
- **Live Session Activity:** Displays the most recent log lines directly on the Home screen.

### 2. Flash
- **1. Fastboot ROM (`.zip`) Flasher:**
  - Streams `.img` files directly from ROM `.zip` archives without manual extraction.
  - Supports both bundled **`flash_all.bat` / `.sh`** scripts and **Auto-Generated Commands** (ordered safely with firmware first).
  - Options include **Target Slot** (`Auto`, `Slot A`, `Slot B`, `A & B`), **Wipe Userdata (-w)**, **Block Bootloader Relock**, and **Auto-Reboot After Flash**.
  - Includes an inline live progress bar inside the card.
- **2. Multi-Partition Queue Flasher:**
  - Pick **multiple `.img` files at once** (e.g., `boot.img`, `init_boot.img`, `vendor_boot.img`, `dtbo.img`, `vbmeta.img`).
  - Automatically strips custom suffixes (e.g., `boot-ksun-...img` → `boot`) to match the real partition name.
  - Choose **Target Slot** (`Auto`, `Slot A`, `Slot B`, or `A & B`), remove individual items if needed, and flash the entire queue sequentially in one tap.
- **3. Single Partition (`.img`) Quick Flasher:**
  - Editable **Target Partition Name** field with quick-select chips for common A/B, dynamic, firmware, and MediaTek/Qualcomm partitions (`boot`, `init_boot`, `recovery`, `vendor_boot`, `dtbo`, `vbmeta`, `super`, `system`, `vendor`, `product`, `odm`, `abl`, `xbl`, `modem`, `preloader`, `lk`, etc.).
- **4. Wipe & Format Utilities:**
  - One-tap buttons for **Erase Cache**, **Erase Metadata**, **Format Data** (`erase:userdata`), and **Erase Misc**.

### 3. Payload (Native `.img` Extractor)
- **Built-in `CrAU` v2 Manifest Parser:** Extracts individual `.img` files or **all partitions at once** directly from an OTA `.zip` or standalone `payload.bin`—no external PC or CLI tool required.
- **Compression Support:** Handles uncompressed (`REPLACE`), `bzip2` (`REPLACE_BZ`), `xz` (`REPLACE_XZ`), and `ZERO` extents.
- **Verify CrAU Manifest Toggle:** Inspects block sizes and operation counts before dumping.
- **Search & Quick Presets:** Filter partitions by name or use one-tap presets: **All**, **Boot / Root Only** (`boot`, `init_boot`, `vendor_boot`, `dtbo`, `vbmeta`, `recovery`), **Firmware**, and **None**.
- **Dual-Engine Saving:** Writes extracted `<partition>.img` files to **`Download/BindasPayloads/`** (using Direct Write when *All Files Access* is granted, or `MediaStore.Downloads` with no permission required).

### 4. Sideload (Dedicated Tab)
- **Synced ADB Sideload (OTA `.zip`):** Streams OTA `.zip` updates over USB OTG to a target device booted into **Recovery → Apply update from ADB**.
- Properly waits for **`A_OKAY`** acknowledgments between chunks and waits for recovery's final **`A_CLSE`** so progress stays in sync with the target device.

### 5. Tools (Quick Control Deck)
- Dedicated 2-column grid of one-tap Fastboot control actions:
  - **Reboot**, **Fastbootd**, **Bootloader**, **Recovery**
  - **Slot A**, **Slot B**
  - **Getvar All**, **Unlock Info**
  - **Power Off**, **Scan USB**

### 6. Console
- **Command Runner:** Send custom Fastboot commands (e.g., `getvar:all`, `reboot-fastboot`, `set_active:a`) directly over USB OTG.
- **Attached File Pickers:** Tap **Pick `.img`** or **Pick OTA** to auto-fill `flash <partition> <file>` or `adb sideload <file>` right into the command box.
- **Telemetry Log:** View real-time `INFO`, `OKAY`, and `FAIL` responses, with one-tap **Clear** and **Export** (share via Android share sheet).

---

## How to Use Bindas Flasher

### 1. Prepare Your Devices
1. **Host Phone:** Install **`Bindas-Flasher.apk`** from **Releases** and allow **Notifications** under *Settings → Apps → Bindas Flasher → Permissions* (keeps background USB transfers alive).
2. **Target Phone:** Boot into **Fastboot mode** (`Power + Volume Down`) for flashing/tools, or **Recovery → Apply update → Apply from ADB** for sideloading.
3. **Cable:** Connect both phones with a **data-capable** USB-C to USB-C cable (or USB-C OTG adapter + data cable).

### 2. Connect via USB OTG
1. Open **Bindas Flasher** on the **Home** tab.
2. Tap the **USB icon** in the top-right corner of the status card and tap **OK** on Android's USB permission prompt.
3. Confirm the status dot turns **green** (`CONNECTED • FASTBOOT` or `CONNECTED • ADB / SIDELOAD`) and the telemetry pills populate.

### 3. Flash a Fastboot ROM (`.zip`)
1. Go to the **Flash** tab (or tap **ROM `.zip`** on Home) and select your Fastboot ROM `.zip`.
2. Choose either the bundled script (`flash_all.bat` / `.sh`) or **Auto Commands**.
3. Pick your **Target Slot** (`Auto`, `Slot A`, `Slot B`, or `A & B`) and configure **Wipe Userdata (-w)**, **Block Bootloader Relock**, and **Auto-Reboot After Flash**.
4. Tap **Flash ROM** and keep the cable firmly connected until the inline progress bar reaches `100%`.

### 4. Flash Multiple `.img` Partitions at Once
1. In the **Flash** tab, scroll to **2. Multi-Partition Queue**.
2. Choose your **Target Slot for Queue** (`Auto`, `Slot A`, `Slot B`, or `A & B`).
3. Tap **Add `.img` Files** and select multiple images together.
4. Review the queued target partitions, remove any unwanted items with the `×` button, and tap **Flash All**.

### 5. Flash a Single Partition (`.img`)
1. In the **Flash** tab, scroll to **3. Single Partition (`.img`)**.
2. Tap **Select `.img` file** (e.g., `boot.img` or `boot-ksun-....img`). The partition field auto-matches the base partition name.
3. Adjust the partition chip or text field if needed, then tap **Flash**.

### 6. Extract `.img` Files From `payload.bin`
1. Open the **Payload** tab (or tap **Payload** on Home).
2. *(Optional)* Tap **Grant All Files Access** for direct file writes into `Download/BindasPayloads/`.
3. Tap **Pick OTA / `.bin`** and choose your OTA `.zip` or `payload.bin`.
4. Use the **Search** bar or **Presets** (`All`, `Boot / Root Only`, `Firmware`, `None`) to check the partitions you want.
5. Tap **Extract** and wait for the inline progress bar to finish. Your `.img` files will appear in **`Download/BindasPayloads/`**.

### 7. ADB Sideload an OTA `.zip`
1. Boot the target phone into **Recovery → Apply update → Apply from ADB**.
2. Open the **Sideload** tab (or tap **Sideload** on Home).
3. Tap **Select OTA `.zip`**, then tap **Sideload**. Wait until both phones report completion.

### 8. Run Quick Controls or Custom Commands
- Use the **Tools** tab for one-tap reboots, slot switching, `getvar:all`, and unlock status checks.
- Use the **Console** tab to type custom Fastboot commands, attach `.img`/OTA files, and **Export** your telemetry log if troubleshooting.

---

## Building From Source

This repository builds a **signed release APK** (`Bindas-Flasher.apk`) automatically via GitHub Actions (`.github/workflows/build_apk.yml`) on every tag push (`v*`):
- **Gradle:** `8.9`
- **Android Gradle Plugin:** `8.7.2`
- **JDK:** `17` (Temurin)
- **Kotlin / Compose:** `2.0.21` / Compose BOM `2024.11.00`
- **Dependencies:** `commons-compress:1.27.1`, `org.tukaani:xz:1.10` (resolved via Google Maven Central mirror in `settings.gradle.kts`)

### Required GitHub Actions Secrets
| Secret Name | Description |
| :--- | :--- |
| `KEYSTORE_BASE64` | Base64-encoded release `.jks` keystore |
| `KEYSTORE_PASSWORD` | Keystore password |
| `KEY_ALIAS` | Key alias inside the keystore |
| `KEY_PASSWORD` | Key password |

---

## Safety Notes
- Always confirm that the ROM or `.img` file matches your exact target device codename.
- Do **not** disconnect the USB-C OTG cable while flashing or sideloading is active.
- Keep **Block Bootloader Relock** enabled when flashing custom ROMs or modified images.
- Keep a safe backup of your release keystore (`bindas-release.jks`) so future app updates can install over existing builds.
