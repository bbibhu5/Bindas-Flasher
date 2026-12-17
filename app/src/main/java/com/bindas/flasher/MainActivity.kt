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
import android.provider.OpenableColumns
import android.provider.Settings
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
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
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
import java.io.File
import java.util.zip.ZipFile

private enum class AppTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    FLASH("Flash", Icons.Rounded.Bolt),
    PAYLOAD("Payload", Icons.Rounded.Inventory2),
    TOOLS("Tools", Icons.Rounded.SystemUpdate),
    CONSOLE("Console", Icons.Rounded.Terminal)
}

private data class QueuedPartitionImage(
    val uri: Uri,
    val fileName: String,
    val partition: String,
    val sizeBytes: Long
)

private val FallbackDarkScheme = darkColorScheme(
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

private val FallbackLightScheme = lightColorScheme(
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
                darkTheme -> FallbackDarkScheme
                else -> FallbackLightScheme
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

    // ROM Flasher state
    var manifest by remember { mutableStateOf<ArchiveManifest?>(null) }
    var selectedScriptName by remember { mutableStateOf<String?>(null) }
    var parsedSteps by remember { mutableStateOf<List<FlashStep>>(emptyList()) }
    var allowWipe by remember { mutableStateOf(false) }
    var blockRelock by remember { mutableStateOf(true) }
    var autoRebootAfterFlash by remember { mutableStateOf(false) }
    var targetSlotMode by remember { mutableStateOf("auto") } // auto, a, b, both

    // Multi-Partition Queue state
    var multiQueue by remember { mutableStateOf<List<QueuedPartitionImage>>(emptyList()) }
    var multiSlotMode by remember { mutableStateOf("auto") } // auto, a, b, both

    // Single Partition Quick Flash state
    var singlePartition by remember { mutableStateOf("boot") }
    var singleImgUri by remember { mutableStateOf<Uri?>(null) }
    var singleImgName by remember { mutableStateOf("Select .img file") }

    // Sideload state
    var sideloadUri by remember { mutableStateOf<Uri?>(null) }
    var sideloadName by remember { mutableStateOf("Select OTA .zip") }
    var sideloadStatus by remember { mutableStateOf("Connect target device in Recovery → ADB Sideload") }

    // Payload Extractor state
    var payloadUri by remember { mutableStateOf<Uri?>(null) }
    var stagedPayloadFile by remember { mutableStateOf<File?>(null) }
    var selectedPayloadPartitions by remember { mutableStateOf<Set<String>>(emptySet()) }
    var payloadInfo by remember { mutableStateOf<PayloadInfo?>(null) }
    var payloadStatus by remember { mutableStateOf("Pick an OTA .zip or payload.bin to extract .img files") }

    // Console state
    var rawCmdInput by remember { mutableStateOf("getvar:all") }
    var consoleAttachedUri by remember { mutableStateOf<Uri?>(null) }
    var consoleAttachedName by remember { mutableStateOf<String?>(null) }
    var consoleAttachedMode by remember { mutableStateOf("fastboot") }

    // Progress & Logs
    var isBusy by remember { mutableStateOf(false) }
    var rawProgress by remember { mutableStateOf(0f) }
    val animatedProgress by animateFloatAsState(
        targetValue = rawProgress,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessLow),
        label = "SmoothProgress"
    )
    var activeTaskLabel by remember { mutableStateOf("Ready") }
    var logs by remember {
        mutableStateOf(
            listOf(
                "Bindas Flasher v9.1 ready.",
                "Connect target device via USB-C OTG cable."
            )
        )
    }

    fun appendLog(msg: String) {
        logs = (logs + msg).takeLast(160)
    }

    fun resolveSlotTargets(basePartition: String, slotMode: String): List<String> {
        val clean = basePartition.trim().lowercase()
        val hasExplicitSlot = clean.endsWith("_a") || clean.endsWith("_b")
        if (hasExplicitSlot || slotMode == "auto") return listOf(clean)
        return when (slotMode) {
            "a" -> listOf("${clean}_a")
            "b" -> listOf("${clean}_b")
            "both" -> listOf("${clean}_a", "${clean}_b")
            else -> listOf(clean)
        }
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

    // Pickers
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

    val multiImgPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            val added = uris.map { u ->
                val name = resolveFileName(context, u)
                val part = BatchScriptParser.inferPartitionFromFileName(name)
                val sz = resolveFileSize(context, u)
                QueuedPartitionImage(u, name, part, sz)
            }
            multiQueue = multiQueue + added
            appendLog("Added ${added.size} image(s) to Multi-Partition Flash Queue.")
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
            payloadStatus = "Staging & parsing payload manifest..."
            scope.launch {
                isBusy = true
                activeTaskLabel = "Parsing payload.bin..."
                PayloadDumper.stageAndInspect(context, it) { st ->
                    payloadStatus = st
                }.onSuccess { (file, info) ->
                    stagedPayloadFile = file
                    payloadInfo = info
                    selectedPayloadPartitions = info.partitions.map { p -> p.name }.toSet()
                    payloadStatus = "Found ${info.partitions.size} partitions (CrAU v${info.formatVersion})"
                    appendLog("Payload parsed: ${info.partitions.size} partitions ready.")
                }.onFailure { err ->
                    stagedPayloadFile = null
                    payloadInfo = null
                    payloadStatus = err.message ?: "Invalid payload"
                    appendLog("Payload error: ${err.message}")
                }
                isBusy = false
            }
        }
    }

    val consoleImgPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            val name = resolveFileName(context, it)
            val part = BatchScriptParser.inferPartitionFromFileName(name)
            consoleAttachedUri = it
            consoleAttachedName = name
            consoleAttachedMode = "fastboot"
            rawCmdInput = "flash $part $name"
            appendLog("Console attached image: $name (partition: $part)")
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
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = CircleShape,
                    color = cs.surface,
                    tonalElevation = 10.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .shadow(16.dp, CircleShape, ambientColor = cs.primary.copy(alpha = 0.25f))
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
                                modifier = Modifier.height(60.dp)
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
                                        modifier = Modifier.size(25.dp)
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
                .padding(horizontal = 16.dp)
        ) {
            Spacer(Modifier.height(10.dp))

            AnimatedVisibility(
                visible = isBusy,
                enter = fadeIn() + expandVertically(spring(dampingRatio = 0.85f)),
                exit = fadeOut() + shrinkVertically()
            ) {
                Box(modifier = Modifier.padding(bottom = 12.dp)) {
                    SectionCard {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    activeTaskLabel,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    color = cs.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                                )
                                Text(
                                    "${(animatedProgress * 100).toInt()}%",
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 13.sp,
                                    color = cs.onSurface
                                )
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

            AnimatedContent(
                targetState = currentTab,
                transitionSpec = {
                    (fadeIn(spring(stiffness = Spring.StiffnessMediumLow)) +
                        slideInVertically(spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)) { it / 18 } +
                        scaleIn(initialScale = 0.96f, animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow))) togetherWith
                    (fadeOut(spring(stiffness = Spring.StiffnessMedium)) +
                        scaleOut(targetScale = 0.97f, animationSpec = spring(stiffness = Spring.StiffnessMedium)))
                },
                label = "SmoothTabSwitch"
            ) { tab ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 26.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    when (tab) {
                        // ==================== HOME TAB ====================
                        AppTab.HOME -> {
                            item {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(32.dp))
                                        .background(Brush.linearGradient(listOf(cs.secondary, cs.primary, cs.tertiary)))
                                        .padding(22.dp)
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Surface(
                                                    shape = CircleShape,
                                                    color = Color.White.copy(alpha = 0.22f),
                                                    modifier = Modifier.size(48.dp)
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Icon(Icons.Rounded.Bolt, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
                                                    }
                                                }
                                                Column {
                                                    Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.28f)) {
                                                        Row(
                                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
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
                                                                if (connectedDevice == null) "V9.1 • USB OTG READY" else "CONNECTED • ${usbMode.label}",
                                                                color = Color.White,
                                                                fontSize = 10.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                maxLines = 1
                                                            )
                                                        }
                                                    }
                                                    Spacer(Modifier.height(4.dp))
                                                    Text(
                                                        "Bindas Flasher",
                                                        fontSize = 24.sp,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        color = Color.White,
                                                        maxLines = 1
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
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            TelemetryPill("DEVICE", deviceProduct, Modifier.weight(1.35f))
                                            TelemetryPill("SLOT", activeSlot.uppercase(), Modifier.weight(0.55f))
                                            TelemetryPill("ARB", antiRollback, Modifier.weight(0.55f))
                                            TelemetryPill(
                                                "STATE",
                                                when (isUnlocked) {
                                                    true -> "OPEN"
                                                    false -> "LOCK"
                                                    null -> "IDLE"
                                                },
                                                Modifier.weight(0.65f)
                                            )
                                        }
                                    }
                                }
                            }
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                                        SectionHeader("Categories", Icons.Rounded.Dashboard)
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            Button(onClick = { currentTab = AppTab.FLASH }, shape = CircleShape, modifier = Modifier.weight(1f).height(52.dp)) {
                                                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Flash", fontWeight = FontWeight.Bold, maxLines = 1)
                                            }
                                            FilledTonalButton(onClick = { currentTab = AppTab.PAYLOAD }, shape = CircleShape, modifier = Modifier.weight(1f).height(52.dp)) {
                                                Icon(Icons.Rounded.Inventory2, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Payload", fontWeight = FontWeight.Bold, maxLines = 1)
                                            }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            FilledTonalButton(onClick = { currentTab = AppTab.TOOLS }, shape = CircleShape, modifier = Modifier.weight(1f).height(52.dp)) {
                                                Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Sideload", fontWeight = FontWeight.Bold, maxLines = 1)
                                            }
                                            FilledTonalButton(onClick = { currentTab = AppTab.CONSOLE }, shape = CircleShape, modifier = Modifier.weight(1f).height(52.dp)) {
                                                Icon(Icons.Rounded.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Console", fontWeight = FontWeight.Bold, maxLines = 1)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // ==================== FLASH TAB ====================
                        AppTab.FLASH -> {
                            // Category 1: Fastboot ROM (.zip) Flasher
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                        SectionHeader("1. Fastboot ROM (.zip)", Icons.Rounded.FolderZip)
                                        Text(
                                            if (manifest != null) "${manifest!!.displayName} • ${manifest!!.imageEntries.size} imgs • ${parsedSteps.size} steps"
                                            else "Supports flash_all.bat / .sh scripts & auto-generated partition queues.",
                                            fontSize = 13.sp,
                                            color = if (manifest != null) cs.tertiary else cs.onSurfaceVariant,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            Button(
                                                onClick = { zipPicker.launch(arrayOf("*/*")) },
                                                shape = CircleShape,
                                                colors = ButtonDefaults.buttonColors(containerColor = cs.secondary),
                                                modifier = Modifier.weight(1f).height(52.dp)
                                            ) {
                                                Icon(Icons.Rounded.FolderZip, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text(if (manifest == null) "Select ROM" else "Change ROM", fontWeight = FontWeight.Bold, maxLines = 1)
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
                                                                                activeTaskLabel = "Wiping userdata..."
                                                                                client.sendCommand("erase:userdata")
                                                                            }
                                                                            is FlashStep.FlashPartition -> {
                                                                                val entry = zip.entries().toList().firstOrNull {
                                                                                    it.name.equals(step.archiveEntryPath, true) || it.name.endsWith(step.archiveEntryPath, true)
                                                                                }
                                                                                if (entry != null) {
                                                                                    for (tPart in resolveSlotTargets(step.partition, targetSlotMode)) {
                                                                                        activeTaskLabel = "Flashing $tPart..."
                                                                                        zip.getInputStream(entry).use { s ->
                                                                                            client.flashStream(tPart, s, entry.size) { _, _ -> }
                                                                                        }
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
                                                                if (autoRebootAfterFlash) {
                                                                    activeTaskLabel = "Rebooting system..."
                                                                    client.sendCommand("reboot")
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
                                                modifier = Modifier.weight(1f).height(52.dp)
                                            ) {
                                                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Flash ROM", fontWeight = FontWeight.Bold, maxLines = 1)
                                            }
                                        }

                                        AnimatedVisibility(visible = manifest != null, enter = fadeIn() + expandVertically()) {
                                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    item {
                                                        FilterChip(
                                                            selected = selectedScriptName == "Auto-Generated",
                                                            onClick = {
                                                                selectedScriptName = "Auto-Generated"
                                                                parsedSteps = BatchScriptParser.generateFromImages(manifest!!.imageEntries)
                                                            },
                                                            label = { Text("Auto Commands") }
                                                        )
                                                    }
                                                    items(manifest!!.scripts.keys.toList()) { name ->
                                                        FilterChip(
                                                            selected = name == selectedScriptName,
                                                            onClick = {
                                                                selectedScriptName = name
                                                                parsedSteps = BatchScriptParser.parse(manifest!!.scripts[name].orEmpty())
                                                            },
                                                            label = { Text(name.substringAfterLast("/")) }
                                                        )
                                                    }
                                                }
                                                Text("Target Slot", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = cs.primary)
                                                SlotSelectorRow(targetSlotMode) { targetSlotMode = it }
                                                ToggleTile("Wipe Userdata (-w)", "Clean flash (erases user data)", allowWipe) { allowWipe = it }
                                                ToggleTile("Block Bootloader Relock", "Prevents accidental relocking", blockRelock) { blockRelock = it }
                                                ToggleTile("Auto-Reboot After Flash", "Reboot to system when finished", autoRebootAfterFlash) { autoRebootAfterFlash = it }
                                                if (manifest != null && manifest!!.imageEntries.isNotEmpty()) {
                                                    Surface(shape = RoundedCornerShape(18.dp), color = cs.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                                                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                            Text("ROM IMAGES PREVIEW (${manifest!!.imageEntries.size})", color = cs.tertiary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                                items(manifest!!.imageEntries.take(25)) { img ->
                                                                    Surface(shape = CircleShape, color = cs.surface) {
                                                                        Text(img.substringAfterLast("/"), fontSize = 11.sp, color = cs.onSurface, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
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

                            // Category 2: Multi-Partition (.img) Queue Flasher
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            SectionHeader("2. Multi-Partition Queue", Icons.Rounded.Layers)
                                            if (multiQueue.isNotEmpty()) {
                                                TextButton(onClick = { multiQueue = emptyList() }) {
                                                    Text("Clear", fontSize = 12.sp, color = cs.onSurfaceVariant)
                                                }
                                            }
                                        }
                                        Text(
                                            "Pick multiple .img files at once (boot, init_boot, vendor_boot, dtbo, vbmeta, etc.) and flash them sequentially.",
                                            fontSize = 13.sp,
                                            color = cs.onSurfaceVariant,
                                            lineHeight = 18.sp
                                        )
                                        Text("Target Slot for Queue", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = cs.primary)
                                        SlotSelectorRow(multiSlotMode) { multiSlotMode = it }
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            FilledTonalButton(
                                                onClick = { multiImgPicker.launch(arrayOf("*/*")) },
                                                shape = CircleShape,
                                                modifier = Modifier.weight(1f).height(52.dp)
                                            ) {
                                                Icon(Icons.Rounded.AddCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Add .img Files", fontWeight = FontWeight.Bold, maxLines = 1)
                                            }
                                            Button(
                                                enabled = !isBusy && connectedDevice != null && multiQueue.isNotEmpty(),
                                                onClick = {
                                                    val dev = connectedDevice ?: return@Button
                                                    val detected = UsbConnectionHelper.findBestInterface(dev) ?: return@Button
                                                    val queueSnapshot = multiQueue
                                                    scope.launch {
                                                        isBusy = true
                                                        safeStartService(context)
                                                        withContext(Dispatchers.IO) {
                                                            val conn = usbManager.openDevice(dev)
                                                            if (conn != null && conn.claimInterface(detected.usbInterface, true)) {
                                                                val client = FastbootUsbClient(conn, detected.usbInterface)
                                                                val totalOps = queueSnapshot.sumOf { resolveSlotTargets(it.partition, multiSlotMode).size }.coerceAtLeast(1)
                                                                var done = 0
                                                                queueSnapshot.forEach { item ->
                                                                    for (tPart in resolveSlotTargets(item.partition, multiSlotMode)) {
                                                                        activeTaskLabel = "Flashing $tPart (${done + 1}/$totalOps)..."
                                                                        context.contentResolver.openInputStream(item.uri)?.use { stream ->
                                                                            client.flashStream(tPart, stream, item.sizeBytes) { _, _ -> }
                                                                                .onSuccess { appendLog("OKAY: Flashed $tPart ← ${item.fileName}") }
                                                                                .onFailure { appendLog("FAIL: $tPart (${it.message})") }
                                                                        }
                                                                        done++
                                                                        rawProgress = done.toFloat() / totalOps
                                                                    }
                                                                }
                                                                client.close()
                                                            }
                                                        }
                                                        safeStopService(context)
                                                        isBusy = false
                                                        activeTaskLabel = "Multi-flash done"
                                                    }
                                                },
                                                shape = CircleShape,
                                                colors = ButtonDefaults.buttonColors(containerColor = cs.tertiary),
                                                modifier = Modifier.weight(1f).height(52.dp)
                                            ) {
                                                Icon(Icons.Rounded.FlashOn, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Flash All (${multiQueue.size})", fontWeight = FontWeight.Bold, maxLines = 1)
                                            }
                                        }
                                        if (multiQueue.isNotEmpty()) {
                                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                multiQueue.forEachIndexed { idx, qItem ->
                                                    Surface(shape = RoundedCornerShape(16.dp), color = cs.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                                                        Row(
                                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                        ) {
                                                            Column(modifier = Modifier.weight(1f)) {
                                                                Text(qItem.fileName, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                                Text("Target: ${resolveSlotTargets(qItem.partition, multiSlotMode).joinToString(", ")}", fontSize = 11.sp, color = cs.primary)
                                                            }
                                                            IconButton(onClick = { multiQueue = multiQueue.toMutableList().also { it.removeAt(idx) } }) {
                                                                Icon(Icons.Rounded.Close, contentDescription = "Remove", tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // Category 3: Single Partition (.img) Quick Flasher
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        SectionHeader("3. Single Partition (.img)", Icons.Rounded.Memory)
                                        OutlinedTextField(
                                            value = singlePartition,
                                            onValueChange = { singlePartition = it.trim() },
                                            label = { Text("Target Partition Name (e.g. boot, init_boot, vendor_boot)") },
                                            singleLine = true,
                                            shape = CircleShape,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            items(listOf(
                                                "boot", "init_boot", "recovery", "vendor_boot", "dtbo",
                                                "vbmeta", "vbmeta_system", "vbmeta_vendor",
                                                "super", "system", "system_ext", "vendor", "product", "odm",
                                                "abl", "xbl", "tz", "hyp", "aop", "modem", "dsp", "bluetooth",
                                                "preloader", "lk", "metadata", "userdata", "cache", "misc"
                                            )) { part ->
                                                FilterChip(
                                                    selected = part == singlePartition,
                                                    onClick = { singlePartition = part },
                                                    label = { Text(part, fontWeight = FontWeight.SemiBold) }
                                                )
                                            }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            OutlinedButton(
                                                onClick = { singleImgPicker.launch(arrayOf("*/*")) },
                                                shape = CircleShape,
                                                modifier = Modifier.weight(1f).height(52.dp)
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
                                                                    client.flashStream(singlePartition, stream, size) { p, _ -> rawProgress = p }
                                                                        .onSuccess { appendLog("OKAY: Flashed $singlePartition!") }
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
                                                modifier = Modifier.height(52.dp)
                                            ) {
                                                Text("Flash", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }

                            // Category 4: Wipe & Format Utilities
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        SectionHeader("4. Wipe & Format Utilities", Icons.Rounded.CleaningServices)
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            GridActionButton("Erase Cache", Icons.Rounded.DeleteSweep, Modifier.weight(1f)) { runQuickCommand("erase:cache") }
                                            GridActionButton("Erase Metadata", Icons.Rounded.FormatClear, Modifier.weight(1f)) { runQuickCommand("erase:metadata") }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            GridActionButton("Format Data", Icons.Rounded.WarningAmber, Modifier.weight(1f)) { runQuickCommand("erase:userdata") }
                                            GridActionButton("Erase Misc", Icons.Rounded.SettingsBackupRestore, Modifier.weight(1f)) { runQuickCommand("erase:misc") }
                                        }
                                    }
                                }
                            }
                        }

                        // ==================== PAYLOAD TAB ====================
                        AppTab.PAYLOAD -> {
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                        SectionHeader("Payload .img Extractor", Icons.Rounded.Inventory2)
                                        Text(payloadStatus, fontSize = 13.sp, color = cs.onSurfaceVariant, lineHeight = 18.sp)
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
                                                Text("Grant All Files Access (Direct Save)", fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            Button(
                                                onClick = { payloadPicker.launch(arrayOf("*/*")) },
                                                shape = CircleShape,
                                                modifier = Modifier.weight(1f).height(52.dp)
                                            ) {
                                                Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Pick OTA / .bin", fontWeight = FontWeight.Bold, maxLines = 1)
                                            }
                                            Button(
                                                enabled = !isBusy && stagedPayloadFile != null && payloadInfo != null && selectedPayloadPartitions.isNotEmpty(),
                                                onClick = {
                                                    val pf = stagedPayloadFile ?: return@Button
                                                    val info = payloadInfo ?: return@Button
                                                    val picked = selectedPayloadPartitions
                                                    scope.launch {
                                                        isBusy = true
                                                        safeStartService(context)
                                                        PayloadDumper.extractPartitions(context, pf, info, picked) { prog, st ->
                                                            rawProgress = prog
                                                            activeTaskLabel = st
                                                            payloadStatus = st
                                                        }.onSuccess { res ->
                                                            appendLog("Extracted ${res.extractedCount} .img file(s) → ${res.displayPath}")
                                                        }.onFailure { err ->
                                                            appendLog("Extract failed: ${err.message}")
                                                        }
                                                        safeStopService(context)
                                                        isBusy = false
                                                    }
                                                },
                                                shape = CircleShape,
                                                colors = ButtonDefaults.buttonColors(containerColor = cs.tertiary),
                                                modifier = Modifier.weight(1f).height(52.dp)
                                            ) {
                                                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Extract (${selectedPayloadPartitions.size})", fontWeight = FontWeight.Bold, maxLines = 1)
                                            }
                                        }
                                    }
                                }
                            }
                            if (payloadInfo != null) {
                                item {
                                    SectionCard {
                                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            SectionHeader("Quick Presets", Icons.Rounded.FilterList)
                                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                item {
                                                    FilterChip(
                                                        selected = selectedPayloadPartitions.size == payloadInfo!!.partitions.size,
                                                        onClick = { selectedPayloadPartitions = payloadInfo!!.partitions.map { it.name }.toSet() },
                                                        label = { Text("All (${payloadInfo!!.partitions.size})") }
                                                    )
                                                }
                                                item {
                                                    val bootSet = setOf("boot", "init_boot", "vendor_boot", "dtbo", "vbmeta", "vbmeta_system", "vbmeta_vendor", "recovery")
                                                    FilterChip(
                                                        selected = false,
                                                        onClick = { selectedPayloadPartitions = payloadInfo!!.partitions.map { it.name }.filter { bootSet.contains(it) }.toSet() },
                                                        label = { Text("Boot / Root Only") }
                                                    )
                                                }
                                                item {
                                                    FilterChip(
                                                        selected = selectedPayloadPartitions.isEmpty(),
                                                        onClick = { selectedPayloadPartitions = emptySet() },
                                                        label = { Text("None") }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                item {
                                    SectionCard {
                                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                            SectionHeader("Embedded Partitions", Icons.Rounded.ViewList)
                                            payloadInfo!!.partitions.forEach { part ->
                                                val isSelected = selectedPayloadPartitions.contains(part.name)
                                                val mb = part.sizeBytes / (1024 * 1024)
                                                Surface(
                                                    onClick = {
                                                        selectedPayloadPartitions = if (isSelected) selectedPayloadPartitions - part.name else selectedPayloadPartitions + part.name
                                                    },
                                                    shape = RoundedCornerShape(18.dp),
                                                    color = if (isSelected) cs.primaryContainer else cs.surfaceVariant,
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Column(modifier = Modifier.weight(1f)) {
                                                            Text("${part.name}.img", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                            Text(if (mb > 0) "$mb MB • ${part.operations.size} ops" else "${part.sizeBytes / 1024} KB • ${part.operations.size} ops", fontSize = 12.sp, color = cs.onSurfaceVariant)
                                                        }
                                                        Checkbox(
                                                            checked = isSelected,
                                                            onCheckedChange = { checked ->
                                                                selectedPayloadPartitions = if (checked) selectedPayloadPartitions + part.name else selectedPayloadPartitions - part.name
                                                            }
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // ==================== TOOLS TAB ====================
                        AppTab.TOOLS -> {
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                        SectionHeader("1. ADB Sideload (OTA .zip)", Icons.Rounded.SystemUpdate)
                                        Text(sideloadStatus, fontSize = 13.sp, color = cs.onSurfaceVariant, lineHeight = 18.sp)
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            OutlinedButton(
                                                onClick = { sideloadPicker.launch(arrayOf("*/*")) },
                                                shape = CircleShape,
                                                modifier = Modifier.weight(1f).height(52.dp)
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
                                                modifier = Modifier.height(52.dp)
                                            ) {
                                                Text("Sideload", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        SectionHeader("2. Fastboot Mode Shortcuts", Icons.Rounded.BuildCircle)
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            GridActionButton("Bootloader", Icons.Rounded.DeveloperMode, Modifier.weight(1f)) { runQuickCommand("reboot-bootloader") }
                                            GridActionButton("Fastbootd", Icons.Rounded.FlashOn, Modifier.weight(1f)) { runQuickCommand("reboot-fastboot") }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            GridActionButton("Recovery", Icons.Rounded.Build, Modifier.weight(1f)) { runQuickCommand("reboot-recovery") }
                                            GridActionButton("Power Off", Icons.Rounded.PowerSettingsNew, Modifier.weight(1f)) { runQuickCommand("oem poweroff") }
                                        }
                                    }
                                }
                            }
                        }

                        // ==================== CONSOLE TAB ====================
                        AppTab.CONSOLE -> {
                            item {
                                SectionCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        SectionHeader("Command Runner & Pickers", Icons.Rounded.Terminal)
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                            FilledTonalButton(
                                                onClick = { consoleImgPicker.launch(arrayOf("*/*")) },
                                                shape = CircleShape,
                                                modifier = Modifier.weight(1f).height(48.dp)
                                            ) {
                                                Icon(Icons.Rounded.Memory, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Pick .img", fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                            }
                                            FilledTonalButton(
                                                onClick = { consoleSideloadPicker.launch(arrayOf("*/*")) },
                                                shape = CircleShape,
                                                modifier = Modifier.weight(1f).height(48.dp)
                                            ) {
                                                Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Pick OTA", fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                            }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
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
                                                modifier = Modifier.height(52.dp)
                                            ) {
                                                Text("Run", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                            item {
                                Surface(
                                    shape = RoundedCornerShape(30.dp),
                                    color = cs.surface,
                                    tonalElevation = 4.dp,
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
                                                Text("TELEMETRY LOG", color = cs.onSurfaceVariant, fontWeight = FontWeight.Bold, fontSize = 12.sp, letterSpacing = 1.sp)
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
                                        logs.takeLast(28).forEach { line ->
                                            Text("› $line", color = cs.onSurface, fontSize = 12.sp, fontFamily = FontFamily.Monospace, lineHeight = 18.sp)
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
private fun SlotSelectorRow(selectedSlot: String, onSelect: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        listOf("auto" to "Auto", "a" to "Slot A", "b" to "Slot B", "both" to "A & B").forEach { (key, label) ->
            FilterChip(
                selected = selectedSlot == key,
                onClick = { onSelect(key) },
                label = { Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) },
                modifier = Modifier.weight(1f)
            )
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
        Text(
            title,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun TelemetryPill(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(shape = RoundedCornerShape(18.dp), color = Color.Black.copy(alpha = 0.24f), modifier = modifier) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
            Text(label, color = Color.White.copy(alpha = 0.80f), fontSize = 9.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(value, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    Surface(shape = RoundedCornerShape(18.dp), color = cs.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, fontSize = 12.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
