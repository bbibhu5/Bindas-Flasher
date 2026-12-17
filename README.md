# Bindas Flasher v8.0

Native Android USB-OTG Fastboot, FastbootD, ADB Sideload, and Payload Dumper utility with **Material 3 Expressive** dynamic Light & Dark theming, a floating pill bottom bar, and a stylish italic handwritten **B** adaptive app icon.

## What's New in v8.0
- **Material 3 Expressive Light & Dark Support:** Automatically adapts to system Light/Dark mode and supports Android 12+ Material You dynamic wallpaper colors (`dynamicDarkColorScheme` / `dynamicLightColorScheme`), with a vibrant fallback palette.
- **Unique Floating Pill Bottom Bar:** Elevated, rounded floating capsule dock with 5 dedicated sections: **Home**, **Flash**, **Payload**, **Tools**, and **Console**.
- **Separate Payload Dumper Section:** Dedicated **Payload** tab for inspecting `CrAU` headers, viewing metadata, and extracting `payload.bin` from any OTA `.zip`.
- **Console File Pickers:** Attach any partition `.img` (auto-populates `fastboot flash <partition> <file>`) or OTA `.zip` (auto-populates `adb sideload <file>`) directly from the **Console** tab.
- **Full `flash-all.bat` / `.sh` & Auto Partition Commands:** Parses real `.bat`/`.sh` scripts AND auto-generates safe ordered commands from `.img` files when no script is present.
- **Stylish Italic Handwritten "B" Icon:** Native Material 3 adaptive vector icon (`mipmap-anydpi-v26/ic_launcher.xml`) featuring a sweeping italic script **B** with monochrome themed-icon support.
- **Kotlin Compile Fixes Included:** All string newline escapes (`\\n`) and raw regexes verified cleanly for Gradle `8.9`.
