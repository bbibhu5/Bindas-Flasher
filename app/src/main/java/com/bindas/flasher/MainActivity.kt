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
import android.os.Environment
import android.provider.Settings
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
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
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

private enum class AppTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    FLASH("Flash", Icons.Rounded.Bolt),
    PAYLOAD("Payload", Icons.Rounded.Inventory2),
    TOOLS("Tools", Icons.Rounded.SystemUpdate),
    CONSOLE("Console", Icons.Rounded.Terminal)
}

private val ExpressiveDarkScheme = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF04131A),
    primaryContainer = Color(0xFF132A46),
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = Color(0xFF818CF8),
    onSecondary = Color(0xFF0F1028),
    secondaryContainer = Color(0xFF1E2247),
    tertiary = Color(0xFF34D399),
    onTertiary = Color(0xFF022017),
    background = Color(0xFF070D17),
    surface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFF18253E),
    onBackground = Color(0xFFF1F5F9),
    onSurface = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFF94A3B8)
)

private val ExpressiveLightScheme = lightColorScheme(
    primary = Color(0xFF0284C7),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0F2FE),
    onPrimaryContainer = Color(0xFF082F49),
    secondary = Color(0xFF4F46E5),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0E7FF),
    tertiary = Color(0xFF059669),
    onTertiary = Color.White,
    background = Color(0xFFF3F6FC),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFE8EEF8),
    onBackground = Color(0xFF0F172A),
    onSurface = Color(0xFF0F172A),
    onSurfaceVariant = Color(0xFF475569)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val context = LocalContext.current
            val darkTheme = isSystemInDarkTheme()
            val colorScheme = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                    if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                }
                darkTheme -> ExpressiveDarkScheme
                else -> ExpressiveLightScheme
            }
            MaterialTheme(colorScheme = colorScheme) {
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
        else context.startService(intent)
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
    val cs = MaterialTheme.colorScheme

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
    var targetSlotMode by remember { mutableStateOf("auto") } // auto, a, b, both
    var blockRelock by remember { mutableStateOf(true) }

    var singlePartition by remember { mutableStateOf("boot") }
    var singleImgUri by remember { mutableStateOf<Uri?>(null) }
    var singleImgName by remember { mutableStateOf("Select .img file") }

    var sideloadUri by remember { mutableStateOf<Uri?>(null) }
    var sideloadName by remember { mutableStateOf("Select OTA .zip") }
    var sideloadStatus by remember { mutableStateOf("Connect target device in Recovery → ADB Sideload") }

    var payloadUri by remember { mutableStateOf<Uri?>(null) }
    var payloadInfo by remember { mutableStateOf<PayloadInfo?>(null) }
    var payloadStatus by remember { mutableStateOf("Select OTA .zip or payload.bin to inspect") }

    var rawCmdInput by remember { mutableStateOf("getvar:all") }
    var consoleAttachedUri by remember { mutableStateOf<Uri?>(null) }
    var consoleAttachedName by remember { mutableStateOf<String?>(null) }
    var consoleAttachedMode by remember { mutableStateOf("fastboot") }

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
                "Bindas Flasher v8.5.1 ready.",
                "Connect target device via USB-C OTG cable."
            )
        )
    }

    fun appendLog(msg: String) {
        logs = (logs + msg).takeLast(140)
    }

    fun runQuickCommand(command: String) {
        val dev = connectedDevice ?: run {
            appendLog("No USB OTG device connected. Tap the USB icon to scan.")
            return
        }
        val detected = UsbConnectionHelper.findBestInterface(dev) ?: run {
            appendLog("No compatible Fastboot/ADB bulk interface found.")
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
                    appendLog("Failed to claim USB interface. Reconnect OTG cable.")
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
            val pi = PendingIntent.getBroadcast(context, 0, Intent(action).apply { setPackage(context.packageName) }, flags)
            if (!usbManager.hasPermission(device)) {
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

                    if (defaultScript != null) {
                        selectedScriptName = defaultScript
                        parsedSteps = BatchScriptParser.parse(inspected.scripts[defaultScript].orEmpty())
                        appendLog("Loaded '$defaultScript' (${parsedSteps.size} steps).")
                    } else if (inspected.imageEntries.isNotEmpty()) {
                        selectedScriptName = "Auto-Generated"
                        parsedSteps = BatchScriptParser.generateFromImages(inspected.imageEntries)
                        appendLog("Auto-generated ${parsedSteps.size} flash commands from .img files.")
                    } else {
                        selectedScriptName = null
                        parsedSteps = emptyList()
                        appendLog("No .img/script found${if (inspected.hasPayloadBin) " — payload.bin found (open Payload tab)." else "."}")
                    }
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
            val inferred = BatchScriptParser.inferPartitionFromFileName(singleImgName)
            singlePartition = inferred
            appendLog("Auto-matched partition '$inferred' for $singleImgName")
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

    // Console-specific pickers for direct .img and ADB sideload commands
    val consoleImgPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            val name = resolveFileName(context, it)
            val part = BatchScriptParser.inferPartitionFromFileName(name)
            consoleAttachedUri = it
            consoleAttachedName = name
            consoleAttachedMode = "fastboot"
            rawCmdInput = "flash $part $name"
            appendLog("Console attached image: $name (auto partition: $part)")
        }
    }

    val consoleSideloadPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            val name = resolveFileName(context, it)
            consoleAttachedUri = it
            consoleAttachedName = name
            consoleAttachedMode = "sideload"
            rawCmdInput = "adb sideload $name"
            appendLog("Console attached OTA: $name")
        }
    }

    Scaffold(
        containerColor = cs.background,
        bottomBar = {
            // Floating Pill Bottom Navigation Dock
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = CircleShape,
                    color = cs.surface,
                    tonalElevation = 8.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .shadow(14.dp, CircleShape, ambientColor = cs.primary.copy(alpha = 0.25f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AppTab.entries.forEach { tab ->
                            val selected = tab == currentTab
                            Surface(
                                onClick = { currentTab = tab },
                                shape = CircleShape,
                                color = if (selected) cs.primary else Color.Transparent,
                                modifier = Modifier.height(62.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = if (selected) 16.dp else 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        tab.icon,
                                        contentDescription = tab.label,
                                        tint = if (selected) cs.onPrimary else cs.onSurfaceVariant,
                                        modifier = Modifier.size(26.dp)
                                    )
                                    if (selected) {
                                        Text(
                                            tab.label,
                                            color = cs.onPrimary,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 18.dp)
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
                                Text(activeTaskLabel, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = cs.primary)
                                Text("${(animatedProgress * 100).toInt()}%", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = cs.onSurface)
                            }
                            LinearProgressIndicator(
                                progress = { animatedProgress },
                                color = cs.primary,
                                trackColor = cs.surfaceVariant,
                                modifier = Modifier.fillMaxWidth().height(9.dp).clip(CircleShape)
                            )
                        }
                    }
                }
            }

            AnimatedContent(targetState = currentTab, label = "TabSwitch") { tab ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    when (tab) {
                        AppTab.HOME -> {
                            item {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(32.dp))
                                        .background(
                                            Brush.linearGradient(
                                                listOf(cs.secondary, cs.primary, cs.tertiary)
                                            )
                                        )
                                        .padding(24.dp)
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                                            ) {
                                                // Stylish italic handwritten B badge
                                                Surface(
                                                    shape = CircleShape,
                                                    color = Color.White.copy(alpha = 0.22f),
                                                    modifier = Modifier.size(50.dp)
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Icon(
                                                            Icons.Rounded.Bolt,
                                                            contentDescription = "Bindas Flasher",
                                                            tint = Color.White,
                                                            modifier = Modifier.size(30.dp)
                                                        )
                                                    }
                                                }
                                                Column {
                                                    Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.26f)) {
                                                        Row(
                                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                        ) {
                                                            Box(
                                                                modifier = Modifier
                                                                    .size(7.dp)
                                                                    .clip(CircleShape)
                                                                    .background(if (connectedDevice == null) Color(0xFFFBBF24) else Color(0xFF34D399))
                                                            )
                                                            Text(
                                                                if (connectedDevice == null) "V8.5.1 • USB OTG READY" else "CONNECTED • ${usbMode.label}",
                                                                color = Color.White,
                                                                fontSize = 10.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                letterSpacing = 1.sp
                                                            )
                                                        }
                                                    }
                                                    Spacer(Modifier.height(4.dp))
                                                    Text(
                                                        "Bindas Flasher",
                                                        fontSize = 26.sp,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        color = Color.White
                                                    )
                                                }
                                            }
                                            Surface(
                                                onClick = { scanUsbDevices() },
                                                shape = CircleShape,
                                                color = Color.White.copy(alpha = 0.96f),
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Icon(Icons.Rounded.Usb, contentDescription = "Scan USB", tint = cs.secondary, modifier = Modifier.size(24.dp))
                                                }
                                            }
                                        }
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
                                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                        SectionHeader("Quick Control Deck", Icons.Rounded.Tune)
                                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                                GridActionButton("Reboot", Icons.Rounded.RestartAlt, Modifier.weight(1f)) { runQuickCommand("reboot") }
                                                GridActionButton("Fastbootd", Icons.Rounded.FlashOn, Modifier.weight(1f)) { runQuickCommand("reboot-fastboot") }
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                                GridActionButton("Bootloader", Icons.Rounded.DeveloperMode, Modifier.weight(1f)) { runQuickCommand("reboot-bootloader") }
                                                GridActionButton("Recovery", Icons.Rounded.Build, Modifier.weight(1f)) { runQuickCommand("reboot-recovery") }
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                                GridActionButton("Slot A", Icons.Rounded.LooksOne, Modifier.weight(1f)) { runQuickCommand("set_active:a") }
                                                GridActionButton("Slot B", Icons.Rounded.LooksTwo, Modifier.weight(1f)) { runQuickCommand("set_active:b") }
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                                GridActionButton("Getvar All", Icons.Rounded.Info, Modifier.weight(1f)) { runQuickCommand("getvar:all") }
                                                GridActionButton("Unlock Info", Icons.Rounded.LockOpen, Modifier.weight(1f)) { runQuickCommand("flashing get_unlock_ability") }
                                            }
                                        }
                                    }
                                }
                            }
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        SectionHeader("Jump to Section", Icons.Rounded.Dashboard)
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            Button(onClick = { currentTab = AppTab.FLASH }, shape = CircleShape, modifier = Modifier.weight(1f).height(52.dp)) {
                                                Icon(Icons.Rounded.Bolt, contentDescription = null)
                                                Spacer(Modifier.width(6.dp))
                                                Text("Flash ROM", fontWeight = FontWeight.Bold)
                                            }
                                            FilledTonalButton(onClick = { currentTab = AppTab.PAYLOAD }, shape = CircleShape, modifier = Modifier.weight(1f).height(52.dp)) {
                                                Icon(Icons.Rounded.Inventory2, contentDescription = null)
                                                Spacer(Modifier.width(6.dp))
                                                Text("Payload", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        AppTab.FLASH -> {
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                        SectionHeader("Fastboot ROM (.zip) Flasher", Icons.Rounded.FolderZip)
                                        Text(
                                            if (manifest != null) "${manifest!!.displayName} • ${manifest!!.imageEntries.size} images • ${parsedSteps.size} steps"
                                            else "Supports flash_all.bat / .sh scripts and auto-generated partition commands.",
                                            fontSize = 13.sp,
                                            color = if (manifest != null) cs.tertiary else cs.onSurfaceVariant,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                                            Button(
                                                onClick = { zipPicker.launch(arrayOf("*/*")) },
                                                shape = CircleShape,
                                                colors = ButtonDefaults.buttonColors(containerColor = cs.secondary),
                                                modifier = Modifier.weight(1.25f).height(54.dp)
                                            ) {
                                                Icon(Icons.Rounded.FolderZip, contentDescription = null)
                                                Spacer(Modifier.width(8.dp))
                                                Text(if (manifest == null) "Select ROM" else "Change ROM", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                            }
                                            Button(
                                                enabled = !isBusy && connectedDevice != null && parsedSteps.isNotEmpty(),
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
                                                                                val entry = zip.entries().toList().firstOrNull {
                                                                                    it.name.equals(step.archiveEntryPath, true) || it.name.endsWith(step.archiveEntryPath, true)
                                                                                }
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
                                                colors = ButtonDefaults.buttonColors(containerColor = cs.tertiary),
                                                modifier = Modifier.weight(0.95f).height(54.dp)
                                            ) {
                                                Icon(Icons.Rounded.Bolt, contentDescription = null)
                                                Spacer(Modifier.width(4.dp))
                                                Text("Flash ROM", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                            }
                                        }

                                        AnimatedVisibility(visible = manifest != null, enter = fadeIn() + expandVertically()) {
                                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    item {
                                                        val sel = selectedScriptName == "Auto-Generated"
                                                        FilterChip(
                                                            selected = sel,
                                                            onClick = {
                                                                selectedScriptName = "Auto-Generated"
                                                                parsedSteps = BatchScriptParser.generateFromImages(manifest!!.imageEntries)
                                                            },
                                                            label = { Text("Auto Commands") }
                                                        )
                                                    }
                                                    items(manifest!!.scripts.keys.toList()) { name ->
                                                        val sel = name == selectedScriptName
                                                        FilterChip(
                                                            selected = sel,
                                                            onClick = {
                                                                selectedScriptName = name
                                                                parsedSteps = BatchScriptParser.parse(manifest!!.scripts[name].orEmpty())
                                                            },
                                                            label = { Text(name.substringAfterLast("/")) }
                                                        )
                                                    }
                                                }
                                                Text("Target Slot", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = cs.primary)
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                                    listOf("auto" to "Auto", "a" to "Slot A", "b" to "Slot B", "both" to "A & B").forEach { (key, label) ->
                                                        FilterChip(
                                                            selected = targetSlotMode == key,
                                                            onClick = { targetSlotMode = key },
                                                            label = { Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                                                            modifier = Modifier.weight(1f)
                                                        )
                                                    }
                                                }
                                                ToggleTile("Wipe Userdata (-w)", "Clean flash (erases data)", allowWipe) { allowWipe = it }
                                                ToggleTile("Block Bootloader Relock", "Prevents accidental relock", blockRelock) { blockRelock = it }
                                                if (parsedSteps.isNotEmpty()) {
                                                    Surface(shape = RoundedCornerShape(18.dp), color = cs.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                                                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                            if (manifest != null && manifest!!.imageEntries.isNotEmpty()) {
                                                                Text("ROM IMAGES PREVIEW (${manifest!!.imageEntries.size})", color = cs.tertiary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                                                                    items(manifest!!.imageEntries.take(25)) { img ->
                                                                        Surface(shape = CircleShape, color = cs.surface) {
                                                                            Text(img.substringAfterLast("/"), fontSize = 11.sp, color = cs.onSurface, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                            Text("GENERATED QUEUE (${parsedSteps.size})", color = cs.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                            parsedSteps.take(8).forEach { step ->
                                                                val cmdText = when (step) {
                                                                    is FlashStep.FlashPartition -> "fastboot flash ${step.partition} ${step.archiveEntryPath.substringAfterLast("/")}"
                                                                    is FlashStep.ErasePartition -> "fastboot erase ${step.partition}"
                                                                    is FlashStep.SetActiveSlot -> "fastboot set_active ${step.slot}"
                                                                    is FlashStep.RebootTarget -> "fastboot reboot ${step.target}"
                                                                    is FlashStep.RawCommand -> "fastboot ${step.command}"
                                                                    is FlashStep.WipeUserdata -> "fastboot erase userdata"
                                                                }
                                                                Text("› $cmdText", color = cs.onSurface, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                        SectionHeader("Single Partition (.img) Flasher", Icons.Rounded.Memory)
                                        OutlinedTextField(
                                            value = singlePartition,
                                            onValueChange = { singlePartition = it.trim() },
                                            label = { Text("Target Partition Name (e.g. boot, init_boot, vendor_boot, super)") },
                                            singleLine = true,
                                            shape = CircleShape,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            items(listOf(
                                                "boot", "init_boot", "recovery", "vendor_boot", "dtbo",
                                                "vbmeta", "vbmeta_system", "vbmeta_vendor",
                                                "super", "system", "system_ext", "vendor", "product", "odm", "odm_dlkm", "vendor_dlkm", "system_dlkm",
                                                "abl", "xbl", "xbl_config", "tz", "hyp", "aop", "devcfg", "rpm", "modem", "dsp", "bluetooth",
                                                "keymaster", "qupfw", "storsec", "uefisecapp", "shrm", "cpucp", "featenabler", "imagefv",
                                                "metadata", "userdata", "cache", "misc", "persist", "frp", "logo", "splash", "dt", "kernel",
                                                "preloader", "lk", "tee", "scp", "sspm", "spmfw", "md1img", "gz", "dpm", "mcupm", "pi_img",
                                                "boot_a", "boot_b", "init_boot_a", "init_boot_b", "recovery_a", "recovery_b", "vendor_boot_a", "vendor_boot_b"
                                            )) { part ->
                                                FilterChip(
                                                    selected = part == singlePartition,
                                                    onClick = { singlePartition = part },
                                                    label = { Text(part, fontWeight = FontWeight.SemiBold) }
                                                )
                                            }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                                            OutlinedButton(
                                                onClick = { singleImgPicker.launch(arrayOf("*/*")) },
                                                shape = CircleShape,
                                                modifier = Modifier.weight(1f).height(54.dp)
                                            ) {
                                                Text(singleImgName, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                                                modifier = Modifier.height(54.dp)
                                            ) {
                                                Text("Flash", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        AppTab.PAYLOAD -> {
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                        SectionHeader("Payload Dumper", Icons.Rounded.Inventory2)
                                        Text(payloadStatus, fontSize = 14.sp, color = cs.onSurfaceVariant)
                                        val hasAllFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                            Environment.isExternalStorageManager()
                                        } else true
                                        if (!hasAllFiles) {
                                            OutlinedButton(
                                                onClick = {
                                                    runCatching {
                                                        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                                                            data = Uri.parse("package:${context.packageName}")
                                                        }
                                                        context.startActivity(intent)
                                                    }.onFailure {
                                                        context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                                                    }
                                                },
                                                shape = CircleShape,
                                                modifier = Modifier.fillMaxWidth().height(48.dp)
                                            ) {
                                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(8.dp))
                                                Text("Grant All Files Access (Optional for Direct Save)", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                                            Button(
                                                onClick = { payloadPicker.launch(arrayOf("*/*")) },
                                                shape = CircleShape,
                                                modifier = Modifier.weight(1f).height(54.dp)
                                            ) {
                                                Icon(Icons.Rounded.Search, contentDescription = null)
                                                Spacer(Modifier.width(6.dp))
                                                Text("Pick OTA / .bin", fontWeight = FontWeight.Bold)
                                            }
                                            Button(
                                                enabled = !isBusy && payloadUri != null,
                                                onClick = {
                                                    val uri = payloadUri ?: return@Button
                                                    scope.launch {
                                                        isBusy = true
                                                        activeTaskLabel = "Extracting payload.bin..."
                                                        if (payloadInfo?.sourceFileName?.endsWith(".bin", true) == true) {
                                                            payloadStatus = "Ready! Selected file is already a payload.bin (${payloadInfo!!.sourceFileName})."
                                                            appendLog("Valid payload.bin loaded. Use the Flash tab for individual .img partitions or pick an OTA .zip to extract payload.bin.")
                                                            isBusy = false
                                                            return@launch
                                                        }
                                                        PayloadDumper.extractPayloadBin(context, uri) { status ->
                                                            payloadStatus = status
                                                            appendLog(status)
                                                        }.onSuccess { res ->
                                                            payloadStatus = "Extracted to ${res.displayPath} (${res.sizeBytes / (1024 * 1024)} MB)"
                                                            appendLog("Open your Files app -> ${res.displayPath}")
                                                        }.onFailure { appendLog("Extract failed: ${it.message}") }
                                                        isBusy = false
                                                    }
                                                },
                                                shape = CircleShape,
                                                colors = ButtonDefaults.buttonColors(containerColor = cs.tertiary),
                                                modifier = Modifier.weight(0.85f).height(54.dp)
                                            ) {
                                                Icon(Icons.Rounded.Download, contentDescription = null)
                                                Spacer(Modifier.width(6.dp))
                                                Text("Extract", fontWeight = FontWeight.Bold)
                                            }
                                        }

                                        if (payloadInfo != null) {
                                            Surface(shape = RoundedCornerShape(20.dp), color = cs.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                                                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Text("PAYLOAD METADATA", color = cs.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                    Text("File: ${payloadInfo!!.sourceFileName}", fontSize = 13.sp, color = cs.onSurface)
                                                    Text("Magic: ${payloadInfo!!.magic}  •  Version: ${payloadInfo!!.formatVersion}", fontSize = 13.sp, color = cs.onSurface)
                                                    Text("Manifest Size: ${payloadInfo!!.manifestSize} bytes", fontSize = 13.sp, color = cs.onSurface)
                                                    Text("Signature Size: ${payloadInfo!!.metadataSignatureSize} bytes", fontSize = 13.sp, color = cs.onSurface)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        AppTab.TOOLS -> {
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                        SectionHeader("ADB Sideload (OTA .zip)", Icons.Rounded.SystemUpdate)
                                        Text(sideloadStatus, fontSize = 13.sp, color = cs.onSurfaceVariant)
                                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                                            OutlinedButton(
                                                onClick = { sideloadPicker.launch(arrayOf("*/*")) },
                                                shape = CircleShape,
                                                modifier = Modifier.weight(1f).height(54.dp)
                                            ) {
                                                Text(sideloadName, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                                                colors = ButtonDefaults.buttonColors(containerColor = cs.secondary),
                                                modifier = Modifier.height(54.dp)
                                            ) {
                                                Text("Sideload", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        AppTab.CONSOLE -> {
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        SectionHeader("Command Runner & File Pickers", Icons.Rounded.Terminal)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                            FilledTonalButton(
                                                onClick = { consoleImgPicker.launch(arrayOf("*/*")) },
                                                shape = CircleShape,
                                                modifier = Modifier.weight(1f).height(46.dp)
                                            ) {
                                                Icon(Icons.Rounded.Memory, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Pick .img", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                            }
                                            FilledTonalButton(
                                                onClick = { consoleSideloadPicker.launch(arrayOf("*/*")) },
                                                shape = CircleShape,
                                                modifier = Modifier.weight(1f).height(46.dp)
                                            ) {
                                                Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Pick OTA", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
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
                                                onClick = {
                                                    val uri = consoleAttachedUri
                                                    val dev = connectedDevice
                                                    if (uri != null && consoleAttachedMode == "sideload" && rawCmdInput.startsWith("adb sideload")) {
                                                        if (dev == null) { appendLog("No OTG device connected."); return@Button }
                                                        val detected = UsbConnectionHelper.findBestInterface(dev) ?: return@Button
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
                                                                        adb.sideloadZip(stream, size) { p, msg -> rawProgress = p; activeTaskLabel = msg }
                                                                            .onSuccess { appendLog("ADB Sideload complete.") }
                                                                            .onFailure { appendLog("Sideload FAIL: ${it.message}") }
                                                                    }
                                                                    adb.close()
                                                                }
                                                            }
                                                            safeStopService(context)
                                                            isBusy = false
                                                        }
                                                    } else if (uri != null && consoleAttachedMode == "fastboot" && rawCmdInput.startsWith("flash ")) {
                                                        if (dev == null) { appendLog("No OTG device connected."); return@Button }
                                                        val part = rawCmdInput.removePrefix("flash ").substringBefore(" ").trim()
                                                        val detected = UsbConnectionHelper.findBestInterface(dev) ?: return@Button
                                                        scope.launch {
                                                            isBusy = true
                                                            activeTaskLabel = "Flashing $part..."
                                                            safeStartService(context)
                                                            withContext(Dispatchers.IO) {
                                                                val conn = usbManager.openDevice(dev)
                                                                if (conn != null && conn.claimInterface(detected.usbInterface, true)) {
                                                                    val client = FastbootUsbClient(conn, detected.usbInterface)
                                                                    val size = resolveFileSize(context, uri)
                                                                    context.contentResolver.openInputStream(uri)?.use { stream ->
                                                                        client.flashStream(part, stream, size) { p, _ -> rawProgress = p }
                                                                            .onSuccess { appendLog("OKAY: Flashed $part!") }
                                                                            .onFailure { appendLog("FAIL: ${it.message}") }
                                                                    }
                                                                    client.close()
                                                                }
                                                            }
                                                            safeStopService(context)
                                                            isBusy = false
                                                        }
                                                    } else {
                                                        runQuickCommand(rawCmdInput.trim())
                                                    }
                                                },
                                                shape = CircleShape,
                                                modifier = Modifier.height(54.dp)
                                            ) {
                                                Text("Run", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                            item {
                                Surface(
                                    shape = RoundedCornerShape(28.dp),
                                    color = cs.surface,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Box(modifier = Modifier.size(9.dp).clip(CircleShape).background(cs.tertiary))
                                                Text("BINDAS TELEMETRY", color = cs.onSurfaceVariant, fontWeight = FontWeight.Bold, fontSize = 12.sp, letterSpacing = 1.sp)
                                            }
                                            Row {
                                                TextButton(onClick = { logs = listOf("Console cleared.") }) {
                                                    Text("Clear", color = cs.onSurfaceVariant, fontSize = 13.sp)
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
                                                    Text("Export", color = cs.primary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                        }
                                        logs.takeLast(24).forEach { line ->
                                            Text("› $line", color = cs.onSurface, fontSize = 13.sp, fontFamily = FontFamily.Monospace, lineHeight = 18.sp)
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
        shape = RoundedCornerShape(30.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(20.dp), content = content)
    }
}

@Composable
private fun SectionHeader(title: String, icon: ImageVector) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun TelemetryPill(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(shape = RoundedCornerShape(20.dp), color = Color.Black.copy(alpha = 0.22f), modifier = modifier) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp)) {
            Text(label, color = Color.White.copy(alpha = 0.80f), fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Text(value, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ActionChipPill(text: String, icon: ImageVector, onClick: () -> Unit) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.clickable { onClick() }) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Text(text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun ToggleTile(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(20.dp), color = cs.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = cs.onSurface)
                Text(subtitle, fontSize = 12.sp, color = cs.onSurfaceVariant)
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

@Composable
private fun GridActionButton(text: String, icon: ImageVector, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = modifier.height(54.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Text(text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
