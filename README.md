# Bindas Flasher

**Bindas Flasher** is a native Android-to-Android USB OTG flashing utility for **Fastboot**, **FastbootD**, **ADB Sideload**, and native **`payload.bin` `.img` extraction**. Designed for Android 8.0 through **Android 17** with adaptive Material 3 dynamic Light & Dark theming, translucent glass cards, smooth spring animations, and a floating capsule navigation dock.

---

## Navigation & App Functions

Bindas Flasher is organized into **7 dedicated tabs** in the bottom floating dock:

### 1. Home
- **Live USB OTG Status Card:** Displays a glowing status dot (amber while awaiting OTG, green when connected), protocol mode (`FASTBOOT` or `ADB / SIDELOAD`), and real-time target telemetry pills (`DEVICE`, `SLOT`, `ARB`, `STATE`).
- **One-Tap USB Scanner:** Tap the USB icon in the top-right corner of the status card to scan connected OTG devices and request Android USB permissions (with full Android 13–15+ broadcast and `PendingIntent` compatibility).
- **Quick File Pickers:** Launch file pickers directly from the Home screen for **ROM `.zip`**, **Pick `.img`**, **Payload**, and **Sideload**, automatically switching to the corresponding tab.
- **Workspace Shortcuts:** One-tap navigation buttons for **ROM Flash**, **Partitions**, **Payload**, and **Tools**.
- **Live Session Activity:** Displays the latest real-time log entries right on the Home screen.

### 2. ROM Flash
- **Fastboot ROM (`.zip`) Flasher:**
  - Streams `.img` files directly from Fastboot ROM `.zip` archives without manual unzipping.
  - Supports bundled **`flash_all.bat` / `.sh`** scripts (with automatic Windows backslash path normalization) as well as **Auto Commands** (firmware-first safe flashing order).
  - Configurable options for **Target Slot** (`Auto`, `Slot A`, `Slot B`, `A & B`), **Wipe Userdata (`-w`)**, **Block Bootloader Relock**, and **Auto-Reboot After Flash**.
- **ROM Flash Preview & Console:** Live progress percentage, status bar, and embedded recent console output inside the tab.

### 3. Partitions
- **Multi-Partition Queue:**
  - Add multiple `.img` files at once and auto-match base partition names from filenames.
  - Choose a **Target Slot for Queue** (`Auto`, `Slot A`, `Slot B`, `A & B`), remove individual items if needed, and flash the entire queue sequentially with **Flash All**.
- **Single Partition (`.img`) Flasher:**
  - Editable **Target Partition Name** field with quick-select chips (`boot`, `init_boot`, `recovery`, `vendor_boot`, `dtbo`, `vbmeta`, `super`, `system`, `vendor`, `product`, `odm`, `abl`, `xbl`, `modem`, `preloader`, `lk`, and more).
  - **Smart Partition Routing:** Automatically retries slot-suffixed targets (e.g., `boot_a` / `boot_b`) and `init_boot` when a bootloader reports that a base partition name does not exist.
  - Reliable **16 KB** USB bulk transfers with stale-packet draining and stream-size fallback.
- **Wipe & Format Utilities:** One-tap buttons for **Erase Cache**, **Erase Metadata**, **Format Data**, and **Erase Misc**.
- **Partition Flash Preview & Console:** Live progress bar and recent telemetry logs directly below the controls.

### 4. Payload
- **Native `CrAU` v2 `.img` Extractor:** Parses and extracts individual or all `.img` partitions directly from an OTA `.zip` or standalone `payload.bin` on-device.
- **Compression Support:** Handles `REPLACE` (raw), `REPLACE_BZ` (`bzip2`), `REPLACE_XZ` (`xz`), and `ZERO` extents.
- **Verify CrAU Manifest Toggle:** Inspects block sizes and operation counts before extraction.
- **Presets & Search:** Filter partitions by name or select with one-tap chips: **All**, **Boot / Root Only**, **Firmware**, and **None**.
- **Dual-Engine Saving:** Saves extracted `<partition>.img` files to **`Download/BindasPayloads/`** using Direct Write (with *All Files Access*) or `MediaStore.Downloads`.

### 5. Sideload
- **Synced ADB Sideload (OTA `.zip`):** Streams OTA `.zip` updates over USB OTG to a target device booted into **Recovery → Apply update from ADB**.
- Completes the full `A_CNXN` → `A_OPEN` → `A_OKAY` handshake before streaming chunks and waits for recovery verification to finish.
- **ADB Sideload Preview & Console:** Displays live transfer progress and recent console logs.

### 6. Tools
- **Quick Control Deck:** 2-column grid of one-tap Fastboot commands:
  - **Reboot**, **Fastbootd**
  - **Bootloader**, **Recovery**
  - **Slot A**, **Slot B**
  - **Getvar All**, **Unlock Info**
  - **Power Off**, **Scan USB**

### 7. Console
- **Command Runner & Pickers:** Execute custom Fastboot commands (e.g., `getvar:all`, `reboot-fastboot`, `set_active:a`) directly over USB OTG.
- **Built-in Pickers:** Tap **Pick `.img`** or **Pick OTA** to auto-fill `flash <partition> <file>` or `adb sideload <file>` in the command bar.
- **Telemetry Log:** View `INFO`, `OKAY`, and `FAIL` responses in real time, with one-tap **Clear** and **Export** buttons.

---

## How to Use Bindas Flasher

### 1. Prepare Your Devices
1. **Host Phone:** Install **`Bindas-Flasher.apk`** from **Releases** and allow **Notifications** under *Settings → Apps → Bindas Flasher → Permissions* so foreground USB transfers stay active.
2. **Target Phone:** Boot into **Fastboot mode** (`Power + Volume Down`) for flashing/tools, or **Recovery → Apply update → Apply from ADB** for sideloading.
3. **Cable:** Connect both devices with a **data-capable** USB-C to USB-C cable (or a USB OTG adapter + data cable).

### 2. Connect via USB OTG
1. Open **Bindas Flasher** on the **Home** tab.
2. Tap the **USB icon** in the top-right corner of the status card and tap **OK** on Android's USB permission dialog.
3. Verify that the indicator dot turns **green** (`CONNECTED • FASTBOOT` or `CONNECTED • ADB / SIDELOAD`) and the telemetry pills update.

### 3. Flash a Fastboot ROM (`.zip`)
1. Open the **ROM Flash** tab (or tap **ROM `.zip`** on **Home**) and choose your Fastboot ROM `.zip`.
2. Select either a bundled script (`flash_all.bat` / `.sh`) or **Auto Commands**.
3. Pick your **Target Slot** (`Auto`, `Slot A`, `Slot B`, or `A & B`) and configure **Wipe Userdata (`-w`)**, **Block Bootloader Relock**, and **Auto-Reboot After Flash**.
4. Tap **Flash ROM** and keep the cable connected until the progress bar reaches `100%`.

### 4. Flash One or Multiple Partitions (`.img`)
- **Multiple images:** Open **Partitions**, choose **Target Slot for Queue**, tap **Add `.img` Files**, review the target partitions, and tap **Flash All**.
- **Single image:** Scroll to **Single Partition (`.img`)**, pick your `.img` file (the partition name auto-matches), adjust the chip or text field if needed, and tap **Flash**.

### 5. Extract `.img` Files From `payload.bin`
1. Open the **Payload** tab (or tap **Payload** on **Home**).
2. *(Optional)* Tap **Grant All Files Access** for direct file writes to `Download/BindasPayloads/`.
3. Tap **Pick OTA / `.bin`** and choose an OTA `.zip` or `payload.bin`.
4. Filter with **Search** or **Presets**, then tap **Extract**. Extracted `.img` files are saved in **`Download/BindasPayloads/`**.

### 6. ADB Sideload an OTA `.zip`
1. Boot the target device into **Recovery → Apply update → Apply from ADB**.
2. Open the **Sideload** tab (or tap **Sideload** on **Home**).
3. Select your OTA `.zip` and tap **Sideload**, then wait until both devices report completion.

### 7. Quick Controls & Custom Commands
- Use the **Tools** tab for one-tap reboots, slot switches, `getvar:all`, and unlock status checks.
- Use the **Console** tab to send manual Fastboot commands, attach `.img`/OTA files, and **Export** your session log.

---

## Safety Notes
- Always verify that the ROM or `.img` file matches your exact target device codename.
- Do **not** unplug the USB-C OTG cable while flashing or sideloading is in progress.
- Keep **Block Bootloader Relock** enabled when flashing custom ROMs or modified partitions.
