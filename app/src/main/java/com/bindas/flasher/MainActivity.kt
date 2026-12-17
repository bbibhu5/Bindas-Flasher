package com.bindas.flasher

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bindas.flasher.archive.ArchiveManifest
import com.bindas.flasher.archive.RomArchiveStreamer
import com.bindas.flasher.payload.PayloadDumper
import com.bindas.flasher.payload.PayloadInfo
import com.bindas.flasher.script.BatchScriptParser
import com.bindas.flasher.script.FlashStep
import com.bindas.flasher.service.FlashingForegroundService
import com.bindas.flasher.usb.AdbSideloadClient
import com.bindas.flasher.usb.FastbootUsbClient
import com.bindas.flasher.usb.UsbConnectionHelper
import com.bindas.flasher.usb.UsbProtocolMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.zip.ZipFile

// New Electric Cyan, Deep Space Navy & Emerald Color Palette
private val BgDeepNavy = Color(0xFF070D17)
private val SurfaceSlate = Color(0xFF0F172A)
private val SurfacePill = Color(0xFF18253E)
private val SurfaceConsole = Color(0xFF09111E)
private val TextPrimary = Color(0xFFF1F5F9)
private val TextSecondary = Color(0xFF94A3B8)
private val AccentCyan = Color(0xFF06B6D4)
private val AccentBlue = Color(0xFF3B82F6)
private val AccentEmerald = Color(0xFF10B981)
private val AccentAmber = Color(0xFFF59E0B)
private val AccentRose = Color(0xFFF43F5E)

private enum class AppTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    FLASH("Flash", Icons.Rounded.Bolt),
    TOOLS("Tools", Icons.Rounded.Build),
    CONSOLE("Console", Icons.Rounded.Terminal)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = AccentCyan,
                    onPrimary = Color(0xFF04131A),
                    secondary = AccentBlue,
                    onSecondary = Color.White,
                    tertiary = AccentEmerald,
                    background = BgDeepNavy,
                    surface = SurfaceSlate,
                    surfaceVariant = SurfacePill,
                    onBackground = TextPrimary,
                    onSurface = TextPrimary,
                    onSurfaceVariant = TextSecondary
                )
            ) {
                BindasFlasherApp()
            }
        }
    }
}

private fun resolveFileName(context: Context, uri: Uri): String {
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: "selected_file"
        }
    }
    return uri.lastPathSegment?.substringAfterLast("/") ?: "selected_file"
}

private fun resolveFileSize(context: Context, uri: Uri): Long {
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
        }
    }
    return runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
    }.getOrDefault(0L)
}

private fun safeStartService(context: Context) {
    runCatching {
        val intent = Intent(context, FlashingForegroundService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }
}

private fun safeStopService(context: Context) {
    runCatching {
        context.stopService(Intent(context, FlashingForegroundService::class.java))
    }
}

@Composable
fun BindasFlasherApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val usbManager = remember { context.getSystemService(Context.USB_SERVICE) as UsbManager }

    var currentTab by remember { mutableStateOf(AppTab.HOME) }
    var connectedDevice by remember { mutableStateOf<UsbDevice?>(null) }
    var usbMode by remember { mutableStateOf(UsbProtocolMode.UNKNOWN) }
    var deviceProduct by remember { mutableStateOf("Awaiting OTG") }
    var activeSlot by remember { mutableStateOf("--") }
    var isUnlocked by remember { mutableStateOf<Boolean?>(null) }
    var antiRollback by remember { mutableStateOf("--") }

    var manifest by remember { mutableStateOf<ArchiveManifest?>(null) }
    var selectedScriptName by remember { mutableStateOf<String?>(null) }
    var parsedSteps by remember { mutableStateOf<List<FlashStep>>(emptyList()) }
    var allowWipe by remember { mutableStateOf(false) }
    var blockRelock by remember { mutableStateOf(true) }

    var singlePartition by remember { mutableStateOf("boot") }
    var singleImgUri by remember { mutableStateOf<Uri?>(null) }
    var singleImgName by remember { mutableStateOf("Select .img file") }

    var sideloadUri by remember { mutableStateOf<Uri?>(null) }
    var sideloadName by remember { mutableStateOf("Select OTA .zip") }
    var sideloadStatus by remember { mutableStateOf("Connect target device in Recovery → ADB Sideload") }

    var payloadUri by remember { mutableStateOf<Uri?>(null) }
    var payloadInfo by remember { mutableStateOf<PayloadInfo?>(null) }
    var payloadStatus by remember { mutableStateOf("Select OTA .zip or payload.bin") }

    var rawCmdInput by remember { mutableStateOf("getvar:all") }

    var isBusy by remember { mutableStateOf(false) }
    var rawProgress by remember { mutableStateOf(0f) }
    val animatedProgress by animateFloatAsState(
        targetValue = rawProgress,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow),
        label = "SmoothProgress"
    )
    var activeTaskLabel by remember { mutableStateOf("Ready") }
    var logs by remember {
        mutableStateOf(
            listOf(
                "Bindas Flasher v6.0 initialized.",
                "Connect target device via USB-C OTG cable."
            )
        )
    }

    fun appendLog(msg: String) {
        logs = (logs + msg).takeLast(100)
    }

    fun runQuickCommand(command: String) {
        val dev = connectedDevice ?: run {
            appendLog("No USB OTG device connected. Tap the USB icon to scan.")
            return
        }
        val detected = UsbConnectionHelper.findBestInterface(dev) ?: run {
            appendLog("No compatible Fastboot/ADB bulk interface found on device.")
            return
        }
        scope.launch {
            withContext(Dispatchers.IO) {
                val conn = usbManager.openDevice(dev)
                if (conn != null && conn.claimInterface(detected.usbInterface, true)) {
                    val client = FastbootUsbClient(conn, detected.usbInterface)
                    appendLog("$ fastboot $command")
                    val res = client.sendCommand(command) { info -> appendLog("INFO: $info") }
                    res.onSuccess { appendLog("OKAY: ${it.ifBlank { "Done" }}") }
                        .onFailure { appendLog("FAIL: ${it.message}") }
                    client.close()
                } else {
                    appendLog("Failed to claim USB interface. Unplug and reconnect OTG cable.")
                }
            }
        }
    }

    fun scanUsbDevices() {
        val device = usbManager.deviceList.values.firstOrNull()
        connectedDevice = device
        if (device != null) {
            val detected = UsbConnectionHelper.findBestInterface(device)
            usbMode = detected?.mode ?: UsbProtocolMode.UNKNOWN
            appendLog("OTG Connected: ${device.productName ?: device.deviceName} [${usbMode.label}]")

            val action = "com.bindas.flasher.USB_PERMISSION"
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pi = PendingIntent.getBroadcast(context, 0, Intent(action), flags)
            if (!usbManager.hasPermission(device)) {
                appendLog("Requesting USB host permission...")
                usbManager.requestPermission(device, pi)
            } else if (detected != null && detected.mode == UsbProtocolMode.FASTBOOT) {
                scope.launch {
                    withContext(Dispatchers.IO) {
                        val conn = usbManager.openDevice(device)
                        if (conn != null && conn.claimInterface(detected.usbInterface, true)) {
                            val client = FastbootUsbClient(conn, detected.usbInterface)
                            deviceProduct = client.sendCommand("getvar:product").getOrDefault("Unknown")
                            activeSlot = client.sendCommand("getvar:current-slot").getOrDefault("a")
                            val unlockedStr = client.sendCommand("getvar:unlocked").getOrDefault("no")
                            isUnlocked = unlockedStr.equals("yes", ignoreCase = true)
                            antiRollback = client.sendCommand("getvar:anti").getOrDefault("N/A")
                            appendLog("Target: $deviceProduct | Slot: ${activeSlot.uppercase()} | Unlocked: $unlockedStr | ARB: $antiRollback")
                            client.close()
                        } else {
                            appendLog("Could not open Fastboot interface.")
                        }
                    }
                }
            } else if (detected?.mode == UsbProtocolMode.ADB_SIDELOAD) {
                deviceProduct = device.productName ?: "ADB Sideload"
                appendLog("Device ready in ADB / Sideload mode.")
            }
        } else {
            usbMode = UsbProtocolMode.UNKNOWN
            deviceProduct = "Awaiting OTG"
            activeSlot = "--"
            isUnlocked = null
            antiRollback = "--"
        }
    }

    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                scanUsbDevices()
            }
        }
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction("com.bindas.flasher.USB_PERMISSION")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        scanUsbDevices()
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    // Use "*/*" so Android file pickers NEVER gray out .zip / .img / payload.bin files
    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            scope.launch {
                val name = resolveFileName(context, it)
                appendLog("Loading ROM archive: $name...")
                activeTaskLabel = "Indexing $name..."
                isBusy = true
                rawProgress = 0.25f
                val result = withContext(Dispatchers.IO) {
                    RomArchiveStreamer(context).inspectArchive(it)
                }
                result.onSuccess { inspected ->
                    manifest = inspected
                    val defaultScript = inspected.scripts.keys.firstOrNull { k ->
                        k.contains("flash_all", true) || k.contains("flash-all", true)
                    } ?: inspected.scripts.keys.firstOrNull()
                    selectedScriptName = defaultScript
                    parsedSteps = defaultScript?.let { n ->
                        BatchScriptParser.parse(inspected.scripts[n].orEmpty())
                    } ?: emptyList()
                    appendLog("Ready: ${inspected.imageEntries.size} images, ${inspected.scripts.size} scripts${if (inspected.hasPayloadBin) ", payload.bin detected" else ""}.")
                }.onFailure { err ->
                    appendLog("ROM load failed: ${err.message}")
                }
                rawProgress = 0f
                isBusy = false
            }
        }
    }

    val singleImgPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            singleImgUri = it
            singleImgName = resolveFileName(context, it)
            appendLog("Selected image: $singleImgName")
        }
    }

    val sideloadPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            sideloadUri = it
            sideloadName = resolveFileName(context, it)
            val mb = resolveFileSize(context, it) / (1024 * 1024)
            sideloadStatus = "Selected: $sideloadName ($mb MB)"
            appendLog("Ready to ADB sideload: $sideloadName ($mb MB)")
        }
    }

    val payloadPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            payloadUri = it
            payloadStatus = "Inspecting CrAU payload header..."
            scope.launch {
                PayloadDumper.inspectPayload(context, it)
                    .onSuccess { info ->
                        payloadInfo = info
                        payloadStatus = "Valid CrAU v${info.formatVersion} • Manifest ${info.manifestSize} B"
                        appendLog("Payload OK: ${info.sourceFileName} (v${info.formatVersion})")
                    }
                    .onFailure { err ->
                        payloadInfo = null
                        payloadStatus = err.message ?: "Invalid payload"
                        appendLog("Payload error: ${err.message}")
                    }
            }
        }
    }

    Scaffold(
        containerColor = BgDeepNavy,
        bottomBar = {
            NavigationBar(
                containerColor = SurfaceSlate,
                tonalElevation = 0.dp
            ) {
                AppTab.entries.forEach { tab ->
                    val selected = tab == currentTab
                    NavigationBarItem(
                        selected = selected,
                        onClick = { currentTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = {
                            Text(
                                tab.label,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 11.sp
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Color(0xFF04131A),
                            selectedTextColor = AccentCyan,
                            indicatorColor = AccentCyan,
                            unselectedIconColor = TextSecondary,
                            unselectedTextColor = TextSecondary
                        )
                    )
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            Spacer(Modifier.height(10.dp))

            AnimatedVisibility(visible = isBusy, enter = fadeIn() + expandVertically()) {
                Box(modifier = Modifier.padding(bottom = 12.dp)) {
                    SectionCard {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(activeTaskLabel, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = AccentCyan)
                                Text("${(animatedProgress * 100).toInt()}%", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = TextPrimary)
                            }
                            LinearProgressIndicator(
                                progress = { animatedProgress },
                                color = AccentCyan,
                                trackColor = SurfacePill,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(CircleShape)
                            )
                        }
                    }
                }
            }

            AnimatedContent(targetState = currentTab, label = "TabSwitch") { tab ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    when (tab) {
                        AppTab.HOME -> {
                            item {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(30.dp))
                                        .background(Brush.linearGradient(listOf(AccentBlue, AccentCyan, AccentEmerald)))
                                        .padding(20.dp)
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column {
                                                Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.22f)) {
                                                    Text(
                                                        if (connectedDevice == null) "V6.0 • USB OTG READY" else "CONNECTED • ${usbMode.label}",
                                                        color = Color.White,
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        letterSpacing = 1.sp,
                                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                                                    )
                                                }
                                                Spacer(Modifier.height(8.dp))
                                                Text(
                                                    "Bindas Flasher",
                                                    fontSize = 28.sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    color = Color.White
                                                )
                                            }
                                            Surface(
                                                onClick = { scanUsbDevices() },
                                                shape = CircleShape,
                                                color = Color.White.copy(alpha = 0.95f),
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Icon(Icons.Rounded.Usb, contentDescription = "Scan USB", tint = AccentBlue, modifier = Modifier.size(24.dp))
                                                }
                                            }
                                        }
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            TelemetryPill("DEVICE", deviceProduct, Modifier.weight(1.35f))
                                            TelemetryPill("SLOT", activeSlot.uppercase(), Modifier.weight(0.6f))
                                            TelemetryPill("ARB", antiRollback, Modifier.weight(0.6f))
                                            TelemetryPill(
                                                "STATE",
                                                when (isUnlocked) {
                                                    true -> "OPEN"
                                                    false -> "LOCK"
                                                    null -> "IDLE"
                                                },
                                                Modifier.weight(0.7f)
                                            )
                                        }
                                    }
                                }
                            }
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        SectionHeader("Quick Control Deck", Icons.Rounded.Tune)
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            item { ActionChipPill("Reboot", Icons.Rounded.RestartAlt) { runQuickCommand("reboot") } }
                                            item { ActionChipPill("Fastbootd", Icons.Rounded.FlashOn) { runQuickCommand("reboot-fastboot") } }
                                            item { ActionChipPill("Bootloader", Icons.Rounded.DeveloperMode) { runQuickCommand("reboot-bootloader") } }
                                            item { ActionChipPill("Recovery", Icons.Rounded.Build) { runQuickCommand("reboot-recovery") } }
                                            item { ActionChipPill("Slot A", Icons.Rounded.LooksOne) { runQuickCommand("set_active:a") } }
                                            item { ActionChipPill("Slot B", Icons.Rounded.LooksTwo) { runQuickCommand("set_active:b") } }
                                            item { ActionChipPill("Getvar All", Icons.Rounded.Info) { runQuickCommand("getvar:all") } }
                                            item { ActionChipPill("Unlock Info", Icons.Rounded.LockOpen) { runQuickCommand("flashing get_unlock_ability") } }
                                        }
                                    }
                                }
                            }
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        SectionHeader("Start Flashing", Icons.Rounded.Dashboard)
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            Button(
                                                onClick = { currentTab = AppTab.FLASH },
                                                shape = CircleShape,
                                                colors = ButtonDefaults.buttonColors(containerColor = AccentCyan),
                                                modifier = Modifier.weight(1f).height(48.dp)
                                            ) {
                                                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Fastboot ROM", fontWeight = FontWeight.Bold)
                                            }
                                            OutlinedButton(
                                                onClick = { currentTab = AppTab.TOOLS },
                                                shape = CircleShape,
                                                modifier = Modifier.weight(1f).height(48.dp)
                                            ) {
                                                Icon(Icons.Rounded.Build, contentDescription = null, modifier = Modifier.size(18.dp), tint = TextPrimary)
                                                Spacer(Modifier.width(6.dp))
                                                Text("ADB / Payload", color = TextPrimary, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        AppTab.FLASH -> {
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        SectionHeader("Fastboot ROM (.zip) Flasher", Icons.Rounded.FolderZip)
                                        if (manifest != null) {
                                            Text(
                                                "${manifest!!.displayName} • ${manifest!!.imageEntries.size} images",
                                                fontSize = 12.sp,
                                                color = AccentEmerald,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                        Button(
                                            onClick = { zipPicker.launch(arrayOf("*/*")) },
                                            shape = CircleShape,
                                            colors = ButtonDefaults.buttonColors(containerColor = AccentBlue),
                                            modifier = Modifier.fillMaxWidth().height(50.dp)
                                        ) {
                                            Icon(Icons.Rounded.FolderZip, contentDescription = null, tint = Color.White)
                                            Spacer(Modifier.width(8.dp))
                                            Text(if (manifest == null) "Select Fastboot ROM (.zip)" else "Change ROM Archive", fontWeight = FontWeight.Bold, color = Color.White)
                                        }

                                        AnimatedVisibility(visible = manifest != null && manifest!!.scripts.isNotEmpty(), enter = fadeIn() + expandVertically()) {
                                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    items(manifest!!.scripts.keys.toList()) { name ->
                                                        val sel = name == selectedScriptName
                                                        Surface(
                                                            shape = CircleShape,
                                                            color = if (sel) AccentCyan else SurfacePill,
                                                            modifier = Modifier.clickable {
                                                                selectedScriptName = name
                                                                parsedSteps = BatchScriptParser.parse(manifest!!.scripts[name].orEmpty())
                                                            }
                                                        ) {
                                                            Text(
                                                                name.substringAfterLast("/"),
                                                                color = if (sel) Color(0xFF04131A) else TextPrimary,
                                                                fontWeight = FontWeight.Bold,
                                                                fontSize = 12.sp,
                                                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                                ToggleTile("Wipe Userdata (-w)", "Clean flash (erases data)", allowWipe, AccentRose) { allowWipe = it }
                                                ToggleTile("Block Bootloader Relock", "Prevents accidental relock", blockRelock, AccentEmerald) { blockRelock = it }
                                            }
                                        }

                                        if (parsedSteps.isNotEmpty()) {
                                            Button(
                                                enabled = !isBusy && connectedDevice != null,
                                                onClick = {
                                                    val dev = connectedDevice ?: return@Button
                                                    val detected = UsbConnectionHelper.findBestInterface(dev) ?: return@Button
                                                    val rom = manifest ?: return@Button
                                                    scope.launch {
                                                        isBusy = true
                                                        safeStartService(context)
                                                        withContext(Dispatchers.IO) {
                                                            val conn = usbManager.openDevice(dev)
                                                            if (conn != null && conn.claimInterface(detected.usbInterface, true)) {
                                                                val client = FastbootUsbClient(conn, detected.usbInterface)
                                                                ZipFile(rom.seekableFile).use { zip ->
                                                                    parsedSteps.forEachIndexed { idx, step ->
                                                                        rawProgress = (idx + 1f) / parsedSteps.size
                                                                        when (step) {
                                                                            is FlashStep.WipeUserdata -> if (allowWipe) {
                                                                                activeTaskLabel = "Wiping userdata"
                                                                                client.sendCommand("erase:userdata")
                                                                            }
                                                                            is FlashStep.FlashPartition -> {
                                                                                val entry = zip.entries().toList().firstOrNull { it.name.endsWith(step.archiveEntryPath) }
                                                                                if (entry != null) {
                                                                                    activeTaskLabel = "Flashing ${step.partition}"
                                                                                    zip.getInputStream(entry).use { s ->
                                                                                        client.flashStream(step.partition, s, entry.size) { _, _ -> }
                                                                                    }
                                                                                }
                                                                            }
                                                                            is FlashStep.ErasePartition -> client.sendCommand("erase:${step.partition}")
                                                                            is FlashStep.SetActiveSlot -> client.sendCommand("set_active:${step.slot}")
                                                                            is FlashStep.RebootTarget -> client.sendCommand("reboot-${step.target}")
                                                                            is FlashStep.RawCommand -> if (!(blockRelock && step.command.contains("lock", true))) {
                                                                                client.sendCommand(step.command)
                                                                            }
                                                                        }
                                                                    }
                                                                }
                                                                client.close()
                                                            }
                                                        }
                                                        safeStopService(context)
                                                        isBusy = false
                                                        activeTaskLabel = "Completed"
                                                        appendLog("ROM flashing sequence completed.")
                                                    }
                                                },
                                                shape = CircleShape,
                                                colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald),
                                                modifier = Modifier.fillMaxWidth().height(50.dp)
                                            ) {
                                                Icon(Icons.Rounded.Bolt, contentDescription = null, tint = Color(0xFF04131A))
                                                Spacer(Modifier.width(8.dp))
                                                Text("Flash ${parsedSteps.size} Steps Now", fontWeight = FontWeight.Bold, color = Color(0xFF04131A))
                                            }
                                        }
                                    }
                                }
                            }
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        SectionHeader("Single Partition (.img) Flasher", Icons.Rounded.Memory)
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            items(listOf("boot", "init_boot", "recovery", "vendor_boot", "vbmeta", "dtbo")) { part ->
                                                val selected = part == singlePartition
                                                Surface(
                                                    shape = CircleShape,
                                                    color = if (selected) AccentCyan else SurfacePill,
                                                    modifier = Modifier.clickable { singlePartition = part }
                                                ) {
                                                    Text(
                                                        part,
                                                        color = if (selected) Color(0xFF04131A) else TextPrimary,
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 12.sp,
                                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                                    )
                                                }
                                            }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            OutlinedButton(
                                                onClick = { singleImgPicker.launch(arrayOf("*/*")) },
                                                shape = CircleShape,
                                                modifier = Modifier.weight(1f).height(48.dp)
                                            ) {
                                                Text(singleImgName, maxLines = 1, overflow = TextOverflow.Ellipsis, color = TextPrimary)
                                            }
                                            Button(
                                                enabled = !isBusy && connectedDevice != null && singleImgUri != null,
                                                onClick = {
                                                    val dev = connectedDevice ?: return@Button
                                                    val detected = UsbConnectionHelper.findBestInterface(dev) ?: return@Button
                                                    val uri = singleImgUri ?: return@Button
                                                    scope.launch {
                                                        isBusy = true
                                                        activeTaskLabel = "Flashing $singlePartition..."
                                                        safeStartService(context)
                                                        withContext(Dispatchers.IO) {
                                                            val conn = usbManager.openDevice(dev)
                                                            if (conn != null && conn.claimInterface(detected.usbInterface, true)) {
                                                                val client = FastbootUsbClient(conn, detected.usbInterface)
                                                                val size = resolveFileSize(context, uri)
                                                                context.contentResolver.openInputStream(uri)?.use { stream ->
                                                                    client.flashStream(singlePartition, stream, size) { p, _ ->
                                                                        rawProgress = p
                                                                    }.onSuccess { appendLog("OKAY: Flashed $singlePartition!") }
                                                                        .onFailure { appendLog("FAIL: ${it.message}") }
                                                                }
                                                                client.close()
                                                            }
                                                        }
                                                        safeStopService(context)
                                                        isBusy = false
                                                    }
                                                },
                                                shape = CircleShape,
                                                colors = ButtonDefaults.buttonColors(containerColor = AccentCyan),
                                                modifier = Modifier.height(48.dp)
                                            ) {
                                                Text("Flash", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        AppTab.TOOLS -> {
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        SectionHeader("ADB Sideload (OTA .zip)", Icons.Rounded.SystemUpdate)
                                        Text(sideloadStatus, fontSize = 12.sp, color = TextSecondary)
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            OutlinedButton(
                                                onClick = { sideloadPicker.launch(arrayOf("*/*")) },
                                                shape = CircleShape,
                                                modifier = Modifier.weight(1f).height(48.dp)
                                            ) {
                                                Text(sideloadName, maxLines = 1, overflow = TextOverflow.Ellipsis, color = TextPrimary)
                                            }
                                            Button(
                                                enabled = !isBusy && connectedDevice != null && sideloadUri != null,
                                                onClick = {
                                                    val dev = connectedDevice ?: return@Button
                                                    val detected = UsbConnectionHelper.findBestInterface(dev) ?: return@Button
                                                    val uri = sideloadUri ?: return@Button
                                                    scope.launch {
                                                        isBusy = true
                                                        activeTaskLabel = "ADB Sideloading..."
                                                        safeStartService(context)
                                                        withContext(Dispatchers.IO) {
                                                            val conn = usbManager.openDevice(dev)
                                                            if (conn != null && conn.claimInterface(detected.usbInterface, true)) {
                                                                val adb = AdbSideloadClient(conn, detected.usbInterface)
                                                                val size = resolveFileSize(context, uri)
                                                                context.contentResolver.openInputStream(uri)?.use { stream ->
                                                                    adb.sideloadZip(stream, size) { p, msg ->
                                                                        rawProgress = p
                                                                        sideloadStatus = msg
                                                                    }.onSuccess { appendLog("ADB Sideload finished.") }
                                                                        .onFailure { appendLog("Sideload FAIL: ${it.message}") }
                                                                }
                                                                adb.close()
                                                            }
                                                        }
                                                        safeStopService(context)
                                                        isBusy = false
                                                    }
                                                },
                                                shape = CircleShape,
                                                colors = ButtonDefaults.buttonColors(containerColor = AccentBlue),
                                                modifier = Modifier.height(48.dp)
                                            ) {
                                                Text("Sideload", fontWeight = FontWeight.Bold, color = Color.White)
                                            }
                                        }
                                    }
                                }
                            }
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        SectionHeader("Payload Dumper (OTA / payload.bin)", Icons.Rounded.Archive)
                                        Text(payloadStatus, fontSize = 12.sp, color = TextSecondary)
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            OutlinedButton(
                                                onClick = { payloadPicker.launch(arrayOf("*/*")) },
                                                shape = CircleShape,
                                                modifier = Modifier.weight(1f).height(48.dp)
                                            ) {
                                                Text("Inspect Payload", maxLines = 1, color = TextPrimary)
                                            }
                                            Button(
                                                enabled = !isBusy && payloadUri != null && payloadInfo?.sourceFileName?.endsWith(".zip", true) == true,
                                                onClick = {
                                                    val uri = payloadUri ?: return@Button
                                                    scope.launch {
                                                        isBusy = true
                                                        activeTaskLabel = "Extracting payload.bin..."
                                                        PayloadDumper.extractPayloadBin(context, uri) { status ->
                                                            payloadStatus = status
                                                            appendLog(status)
                                                        }.onFailure {
                                                            appendLog("Extract failed: ${it.message}")
                                                        }
                                                        isBusy = false
                                                    }
                                                },
                                                shape = CircleShape,
                                                colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald),
                                                modifier = Modifier.height(48.dp)
                                            ) {
                                                Text("Extract", fontWeight = FontWeight.Bold, color = Color(0xFF04131A))
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        AppTab.CONSOLE -> {
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        SectionHeader("Custom Fastboot Command", Icons.Rounded.Terminal)
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            OutlinedTextField(
                                                value = rawCmdInput,
                                                onValueChange = { rawCmdInput = it },
                                                singleLine = true,
                                                shape = CircleShape,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Button(
                                                onClick = { runQuickCommand(rawCmdInput.trim()) },
                                                shape = CircleShape,
                                                colors = ButtonDefaults.buttonColors(containerColor = AccentCyan),
                                                modifier = Modifier.height(50.dp)
                                            ) {
                                                Text("Run", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                            item {
                                Surface(
                                    shape = RoundedCornerShape(26.dp),
                                    color = SurfaceConsole,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(18.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(AccentEmerald))
                                                Text(
                                                    "BINDAS TELEMETRY",
                                                    color = TextSecondary,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 11.sp,
                                                    letterSpacing = 1.sp
                                                )
                                            }
                                            Row {
                                                TextButton(onClick = { logs = listOf("Console cleared.") }) {
                                                    Text("Clear", color = TextSecondary, fontSize = 12.sp)
                                                }
                                                TextButton(
                                                    onClick = {
                                                        val share = Intent(Intent.ACTION_SEND).apply {
                                                            type = "text/plain"
                                                            putExtra(Intent.EXTRA_TEXT, logs.joinToString("\n"))
                                                        }
                                                        context.startActivity(Intent.createChooser(share, "Export Bindas Flasher Log"))
                                                    }
                                                ) {
                                                    Text("Export", color = AccentCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                        }
                                        logs.takeLast(20).forEach { line ->
                                            Text(
                                                "› $line",
                                                color = TextPrimary,
                                                fontSize = 12.sp,
                                                fontFamily = FontFamily.Monospace,
                                                lineHeight = 16.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(26.dp),
        color = SurfaceSlate,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp), content = content)
    }
}

@Composable
private fun SectionHeader(title: String, icon: ImageVector) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(20.dp))
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
    }
}

@Composable
private fun TelemetryPill(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(shape = RoundedCornerShape(18.dp), color = Color.Black.copy(alpha = 0.22f), modifier = modifier) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)) {
            Text(label, color = Color.White.copy(alpha = 0.80f), fontSize = 9.sp, fontWeight = FontWeight.Bold)
            Text(value, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ActionChipPill(text: String, icon: ImageVector, onClick: () -> Unit) {
    Surface(shape = CircleShape, color = SurfacePill, modifier = Modifier.clickable { onClick() }) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(icon, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(16.dp))
            Text(text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
        }
    }
}

@Composable
private fun ToggleTile(
    title: String,
    subtitle: String,
    checked: Boolean,
    accent: Color,
    onCheckedChange: (Boolean) -> Unit
) {
    Surface(shape = RoundedCornerShape(18.dp), color = SurfacePill, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = TextPrimary)
                Text(subtitle, fontSize = 11.sp, color = TextSecondary)
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = accent)
            )
        }
    }
}
