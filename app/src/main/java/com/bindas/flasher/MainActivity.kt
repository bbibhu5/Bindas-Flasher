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
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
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
import kotlin.math.cos
import kotlin.math.sin

private enum class AppTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    ROM_FLASH("ROM Flash", Icons.Rounded.FolderZip),
    PART_FLASH("Partitions", Icons.Rounded.Memory),
    PAYLOAD("Payload", Icons.Rounded.Inventory2),
    SIDELOAD("Sideload", Icons.Rounded.SystemUpdate),
    TOOLS("Tools", Icons.Rounded.Tune),
    CONSOLE("Console", Icons.Rounded.Terminal)
}

private data class QueuedPartitionImage(
    val uri: Uri,
    val fileName: String,
    val partition: String,
    val sizeBytes: Long
)

private val ExpressiveDarkScheme = darkColorScheme(
    primary = Color(0xFF7DD3FC),
    onPrimary = Color(0xFF041C2C),
    primaryContainer = Color(0xFF153B5E),
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = Color(0xFFA5B4FC),
    onSecondary = Color(0xFF141842),
    secondaryContainer = Color(0xFF252A63),
    tertiary = Color(0xFF6EE7B7),
    onTertiary = Color(0xFF022C22),
    background = Color(0xFF060B18),
    surface = Color(0xFF0E172A),
    surfaceVariant = Color(0xFF1B2945),
    onBackground = Color(0xFFF1F5F9),
    onSurface = Color(0xFFF8FAFC),
    onSurfaceVariant = Color(0xFF94A3B8)
)

private val ExpressiveLightScheme = lightColorScheme(
    primary = Color(0xFF0284C7),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8F0FF),
    onPrimaryContainer = Color(0xFF082F49),
    secondary = Color(0xFF4F46E5),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0E7FF),
    tertiary = Color(0xFF059669),
    onTertiary = Color.White,
    background = Color(0xFFEEF4FF),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFE2EBF8),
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
                BindasFlasherApp(darkTheme = darkTheme)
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
            if (c.moveToFirst() && !c.isNull(0)) {
                val sz = c.getLong(0)
                if (sz > 0L) return sz
            }
        }
    }
    val afdLen = runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
    }.getOrDefault(-1L)
    if (afdLen > 0L) return afdLen

    return runCatching {
        context.contentResolver.openInputStream(uri)?.use { inp ->
            val buf = ByteArray(65536)
            var total = 0L
            while (true) {
                val r = inp.read(buf)
                if (r <= 0) break
                total += r
            }
            total
        } ?: 0L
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
private fun LiquidGlassAmbientBackdrop(darkTheme: Boolean) {
    val cs = MaterialTheme.colorScheme
    val inf = rememberInfiniteTransition(label = "AmbientOrbs")
    val phase by inf.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2).toFloat(),
        animationSpec = infiniteRepeatable(tween(18000, easing = LinearEasing), RepeatMode.Restart),
        label = "OrbPhase"
    )
    val orbAlpha = if (darkTheme) 0.34f else 0.28f

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .blur(radius = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 90.dp else 40.dp)
        ) {
            val w = size.width
            val h = size.height
            drawCircle(
                color = cs.primary.copy(alpha = orbAlpha),
                radius = w * 0.52f,
                center = Offset(
                    x = w * (0.25f + 0.14f * cos(phase)),
                    y = h * (0.18f + 0.08f * sin(phase))
                )
            )
            drawCircle(
                color = cs.secondary.copy(alpha = orbAlpha),
                radius = w * 0.48f,
                center = Offset(
                    x = w * (0.82f + 0.12f * sin(phase * 1.1f)),
                    y = h * (0.48f + 0.10f * cos(phase))
                )
            )
            drawCircle(
                color = cs.tertiary.copy(alpha = orbAlpha * 0.9f),
                radius = w * 0.44f,
                center = Offset(
                    x = w * (0.35f + 0.15f * cos(phase * 0.8f + 1.5f)),
                    y = h * (0.84f + 0.07f * sin(phase * 0.9f))
                )
            )
        }
    }
}

@Composable
fun BindasFlasherApp(darkTheme: Boolean) {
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
    var targetSlotMode by remember { mutableStateOf("auto") }

    // Multi-Partition Queue state
    var multiQueue by remember { mutableStateOf<List<QueuedPartitionImage>>(emptyList()) }
    var multiSlotMode by remember { mutableStateOf("auto") }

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
    var payloadSearchQuery by remember { mutableStateOf("") }
    var payloadVerifyChecksum by remember { mutableStateOf(true) }

    // Console state
    var rawCmdInput by remember { mutableStateOf("getvar:all") }
    var consoleAttachedUri by remember { mutableStateOf<Uri?>(null) }
    var consoleAttachedName by remember { mutableStateOf<String?>(null) }
    var consoleAttachedMode by remember { mutableStateOf("fastboot") }

    // Section-scoped live progress preview state
    var isBusy by remember { mutableStateOf(false) }
    var activeSection by remember { mutableStateOf("none") }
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
                "Bindas Flasher v10.0 ready.",
                "Connect target device via USB-C OTG cable."
            )
        )
    }

    fun appendLog(msg: String) {
        logs = (logs + msg).takeLast(180)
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

    suspend fun flashPartitionSmart(
        client: FastbootUsbClient,
        partition: String,
        uri: Uri,
        byteSize: Long,
        onProg: (Float) -> Unit
    ): Result<String> {
        val candidates = mutableListOf(partition.lowercase())
        val base = partition.removeSuffix("_a").removeSuffix("_b").lowercase()
        val slotSuffix = if (activeSlot.equals("b", true)) "_b" else "_a"
        if (!candidates.contains("$base$slotSuffix")) candidates.add("$base$slotSuffix")
        if (base == "boot" && !candidates.contains("init_boot")) candidates.add("init_boot")
        if (base == "boot" && !candidates.contains("init_boot$slotSuffix")) candidates.add("init_boot$slotSuffix")

        var lastError: Throwable = Exception("Partition does not exist")
        for (target in candidates) {
            var res: Result<Unit>? = null
            context.contentResolver.openInputStream(uri)?.use { stream ->
                res = client.flashStream(target, stream, byteSize) { p, _ -> onProg(p) }
            }
            if (res?.isSuccess == true) {
                if (target != partition.lowercase()) {
                    appendLog("Auto-routed '$partition' → '$target' (matched bootloader partition table)")
                }
                return Result.success(target)
            }
            val err = res?.exceptionOrNull() ?: Exception("Unknown flash error")
            lastError = err
            val msg = err.message.orEmpty()
            if (!msg.contains("partition does not exist", true) && !msg.contains("partition not exist", true)) {
                return Result.failure(err)
            }
        }
        return Result.failure(lastError)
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
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                0
            }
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
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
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
                activeSection = "rom"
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
                activeSection = "payload"
                activeTaskLabel = "Parsing payload.bin..."
                rawProgress = 0.2f
                PayloadDumper.stageAndInspect(context, it) { st ->
                    payloadStatus = st
                    activeTaskLabel = st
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
                rawProgress = 0f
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

    Box(modifier = Modifier.fillMaxSize()) {
        LiquidGlassAmbientBackdrop(darkTheme = darkTheme)

        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    LiquidGlassPill(
                        darkTheme = darkTheme,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(78.dp)
                            .shadow(20.dp, CircleShape, ambientColor = cs.primary.copy(alpha = 0.28f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AppTab.entries.forEach { tab ->
                                val selected = tab == currentTab
                                Surface(
                                    onClick = { currentTab = tab },
                                    shape = CircleShape,
                                    color = if (selected) cs.primary else Color.Transparent,
                                    modifier = Modifier
                                        .height(60.dp)
                                        .then(if (selected) Modifier.padding(horizontal = 2.dp) else Modifier.weight(1f))
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .padding(horizontal = if (selected) 14.dp else 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center
                                    ) {
                                        Icon(
                                            tab.icon,
                                            contentDescription = tab.label,
                                            tint = if (selected) cs.onPrimary else cs.onSurfaceVariant,
                                            modifier = Modifier.size(28.dp)
                                        )
                                        AnimatedVisibility(
                                            visible = selected,
                                            enter = fadeIn(spring(stiffness = Spring.StiffnessMedium)) + expandVertically(),
                                            exit = fadeOut(spring(stiffness = Spring.StiffnessHigh)) + shrinkVertically()
                                        ) {
                                            Row {
                                                Spacer(Modifier.width(6.dp))
                                                Text(
                                                    tab.label,
                                                    color = cs.onPrimary,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 14.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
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
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 16.dp)
            ) {
                Spacer(Modifier.height(10.dp))

                AnimatedContent(
                    targetState = currentTab,
                    transitionSpec = {
                        (fadeIn(spring(stiffness = Spring.StiffnessMediumLow)) +
                            slideInVertically(spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMediumLow)) { it / 16 } +
                            scaleIn(initialScale = 0.95f, animationSpec = spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMediumLow))) togetherWith
                        (fadeOut(spring(stiffness = Spring.StiffnessMedium)) +
                            scaleOut(targetScale = 0.97f, animationSpec = spring(stiffness = Spring.StiffnessMedium)))
                    },
                    label = "LiquidGlassTabSwitch"
                ) { tab ->
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        when (tab) {
                            AppTab.HOME -> {
                                item {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(32.dp))
                                            .background(Brush.linearGradient(listOf(cs.secondary, cs.primary, cs.tertiary)))
                                            .border(1.dp, Color.White.copy(alpha = 0.32f), RoundedCornerShape(32.dp))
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
                                                        color = Color.White.copy(alpha = 0.24f),
                                                        modifier = Modifier.size(48.dp)
                                                    ) {
                                                        Box(contentAlignment = Alignment.Center) {
                                                            Icon(Icons.Rounded.Bolt, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
                                                        }
                                                    }
                                                    Column {
                                                        Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.26f)) {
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
                                                                    if (connectedDevice == null) "V10.0 • USB OTG READY" else "CONNECTED • ${usbMode.label}",
                                                                    color = Color.White,
                                                                    fontSize = 11.sp,
                                                                    fontWeight = FontWeight.Bold,
                                                                    maxLines = 1
                                                                )
                                                            }
                                                        }
                                                        Spacer(Modifier.height(4.dp))
                                                        Text(
                                                            "Bindas Flasher",
                                                            fontSize = 27.sp,
                                                            fontWeight = FontWeight.ExtraBold,
                                                            color = Color.White,
                                                            maxLines = 1
                                                        )
                                                    }
                                                }
                                                Surface(
                                                    onClick = { scanUsbDevices() },
                                                    shape = CircleShape,
                                                    color = Color.White.copy(alpha = 0.94f),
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
                                    GlassCard(darkTheme = darkTheme) {
                                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            SectionHeader("Quick File Pickers", Icons.Rounded.FolderOpen)
                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                                Button(
                                                    onClick = { currentTab = AppTab.ROM_FLASH; zipPicker.launch(arrayOf("*/*")) },
                                                    shape = CircleShape,
                                                    modifier = Modifier.weight(1f).height(56.dp)
                                                ) {
                                                    Icon(Icons.Rounded.FolderZip, contentDescription = null, modifier = Modifier.size(20.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("ROM .zip", fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                                                }
                                                FilledTonalButton(
                                                    onClick = { currentTab = AppTab.PART_FLASH; singleImgPicker.launch(arrayOf("*/*")) },
                                                    shape = CircleShape,
                                                    modifier = Modifier.weight(1f).height(56.dp)
                                                ) {
                                                    Icon(Icons.Rounded.Memory, contentDescription = null, modifier = Modifier.size(20.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("Pick .img", fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                                                }
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                                FilledTonalButton(
                                                    onClick = { currentTab = AppTab.PAYLOAD; payloadPicker.launch(arrayOf("*/*")) },
                                                    shape = CircleShape,
                                                    modifier = Modifier.weight(1f).height(56.dp)
                                                ) {
                                                    Icon(Icons.Rounded.Inventory2, contentDescription = null, modifier = Modifier.size(20.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("Payload", fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                                                }
                                                FilledTonalButton(
                                                    onClick = { currentTab = AppTab.SIDELOAD; sideloadPicker.launch(arrayOf("*/*")) },
                                                    shape = CircleShape,
                                                    modifier = Modifier.weight(1f).height(56.dp)
                                                ) {
                                                    Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(20.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("Sideload", fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                                                }
                                            }
                                        }
                                    }
                                }

                                item {
                                    GlassCard(darkTheme = darkTheme) {
                                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            SectionHeader("Workspace", Icons.Rounded.Dashboard)
                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                                Button(onClick = { currentTab = AppTab.ROM_FLASH }, shape = CircleShape, modifier = Modifier.weight(1f).height(54.dp)) {
                                                    Icon(Icons.Rounded.FolderZip, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("ROM Flash", fontWeight = FontWeight.Bold, maxLines = 1)
                                                }
                                                FilledTonalButton(onClick = { currentTab = AppTab.PART_FLASH }, shape = CircleShape, modifier = Modifier.weight(1f).height(54.dp)) {
                                                    Icon(Icons.Rounded.Memory, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("Partitions", fontWeight = FontWeight.Bold, maxLines = 1)
                                                }
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                                FilledTonalButton(onClick = { currentTab = AppTab.PAYLOAD }, shape = CircleShape, modifier = Modifier.weight(1f).height(54.dp)) {
                                                    Icon(Icons.Rounded.Inventory2, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("Payload", fontWeight = FontWeight.Bold, maxLines = 1)
                                                }
                                                FilledTonalButton(onClick = { currentTab = AppTab.TOOLS }, shape = CircleShape, modifier = Modifier.weight(1f).height(54.dp)) {
                                                    Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("Tools", fontWeight = FontWeight.Bold, maxLines = 1)
                                                }
                                            }
                                        }
                                    }
                                }

                                item {
                                    GlassCard(darkTheme = darkTheme) {
                                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                            SectionHeader("Live Session Activity", Icons.Rounded.History)
                                            logs.takeLast(5).forEach { line ->
                                                Text("› $line", color = cs.onSurfaceVariant, fontSize = 15.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                    }
                                }
                            }

                            AppTab.ROM_FLASH -> {
                                item {
                                    GlassCard(darkTheme = darkTheme) {
                                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                            SectionHeader("Fastboot ROM (.zip) Flasher", Icons.Rounded.FolderZip)
                                            Text(
                                                if (manifest != null) "${manifest!!.displayName} • ${manifest!!.imageEntries.size} imgs • ${parsedSteps.size} steps"
                                                else "Supports flash_all.bat / .sh scripts & auto-generated partition queues.",
                                                fontSize = 15.sp,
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
                                                    modifier = Modifier.weight(1f).height(54.dp)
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
                                                            activeSection = "rom"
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
                                                    modifier = Modifier.weight(1f).height(54.dp)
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
                                                    Text("Target Slot", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = cs.primary)
                                                    SlotSelectorRow(targetSlotMode) { targetSlotMode = it }
                                                    ToggleTile("Wipe Userdata (-w)", "Clean flash (erases user data)", allowWipe) { allowWipe = it }
                                                    ToggleTile("Block Bootloader Relock", "Prevents accidental relocking", blockRelock) { blockRelock = it }
                                                    ToggleTile("Auto-Reboot After Flash", "Reboot to system when finished", autoRebootAfterFlash) { autoRebootAfterFlash = it }
                                                }
                                            }
                                        }
                                    }
                                }
                                item {
                                    SectionPreviewConsole(
                                        darkTheme = darkTheme,
                                        sectionTitle = "ROM Flash",
                                        statusText = if (isBusy && activeSection == "rom") activeTaskLabel else (manifest?.displayName ?: "Idle — Select a Fastboot ROM .zip"),
                                        isBusy = isBusy && activeSection == "rom",
                                        progress = if (activeSection == "rom") animatedProgress else 0f,
                                        recentLogs = logs
                                    )
                                }
                            }

                            AppTab.PART_FLASH -> {
                                item {
                                    GlassCard(darkTheme = darkTheme) {
                                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                SectionHeader("Multi-Partition Queue", Icons.Rounded.Layers)
                                                if (multiQueue.isNotEmpty()) {
                                                    TextButton(onClick = { multiQueue = emptyList() }) {
                                                        Text("Clear", fontSize = 15.sp, color = cs.onSurfaceVariant)
                                                    }
                                                }
                                            }
                                            Text("Target Slot for Queue", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = cs.primary)
                                            SlotSelectorRow(multiSlotMode) { multiSlotMode = it }
                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                                FilledTonalButton(
                                                    onClick = { multiImgPicker.launch(arrayOf("*/*")) },
                                                    shape = CircleShape,
                                                    modifier = Modifier.weight(1f).height(54.dp)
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
                                                            activeSection = "multi"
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
                                                                            flashPartitionSmart(client, tPart, item.uri, item.sizeBytes) { }
                                                                                .onSuccess { actualPart -> appendLog("OKAY: Flashed $actualPart ← ${item.fileName}") }
                                                                                .onFailure { err -> appendLog("FAIL: $tPart (${err.message})") }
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
                                                    modifier = Modifier.weight(1f).height(54.dp)
                                                ) {
                                                    Icon(Icons.Rounded.FlashOn, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text("Flash All (${multiQueue.size})", fontWeight = FontWeight.Bold, maxLines = 1)
                                                }
                                            }
                                            if (multiQueue.isNotEmpty()) {
                                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    multiQueue.forEachIndexed { idx, qItem ->
                                                        Surface(shape = RoundedCornerShape(16.dp), color = cs.surfaceVariant.copy(alpha = 0.65f), modifier = Modifier.fillMaxWidth()) {
                                                            Row(
                                                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                            ) {
                                                                Column(modifier = Modifier.weight(1f)) {
                                                                    Text(qItem.fileName, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                                    Text("Target: ${resolveSlotTargets(qItem.partition, multiSlotMode).joinToString(", ")}", fontSize = 14.sp, color = cs.primary)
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

                                item {
                                    GlassCard(darkTheme = darkTheme) {
                                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            SectionHeader("Single Partition (.img)", Icons.Rounded.Memory)
                                            OutlinedTextField(
                                                value = singlePartition,
                                                onValueChange = { singlePartition = it.trim() },
                                                label = { Text("Target Partition Name (e.g. boot, init_boot, boot_a)") },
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
                                                            activeSection = "single"
                                                            activeTaskLabel = "Flashing $singlePartition..."
                                                            safeStartService(context)
                                                            withContext(Dispatchers.IO) {
                                                                val conn = usbManager.openDevice(dev)
                                                                if (conn != null && conn.claimInterface(detected.usbInterface, true)) {
                                                                    val client = FastbootUsbClient(conn, detected.usbInterface)
                                                                    val size = resolveFileSize(context, uri)
                                                                    flashPartitionSmart(client, singlePartition, uri, size) { p ->
                                                                        rawProgress = p
                                                                    }.onSuccess { actualPart ->
                                                                        appendLog("OKAY: Flashed $actualPart!")
                                                                    }.onFailure { err ->
                                                                        appendLog("FAIL: ${err.message}")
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

                                item {
                                    GlassCard(darkTheme = darkTheme) {
                                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            SectionHeader("Wipe & Format Utilities", Icons.Rounded.CleaningServices)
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

                                item {
                                    SectionPreviewConsole(
                                        darkTheme = darkTheme,
                                        sectionTitle = "Partition Flash",
                                        statusText = if (isBusy && (activeSection == "single" || activeSection == "multi")) activeTaskLabel else "Ready — Target: $singlePartition",
                                        isBusy = isBusy && (activeSection == "single" || activeSection == "multi"),
                                        progress = if (activeSection == "single" || activeSection == "multi") animatedProgress else 0f,
                                        recentLogs = logs
                                    )
                                }
                            }

                            AppTab.PAYLOAD -> {
                                item {
                                    GlassCard(darkTheme = darkTheme) {
                                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                            SectionHeader("Payload .img Extractor", Icons.Rounded.Inventory2)
                                            Text(payloadStatus, fontSize = 15.sp, color = cs.onSurfaceVariant, lineHeight = 20.sp)
                                            InlineProgressPreview(
                                                visible = isBusy && activeSection == "payload",
                                                label = activeTaskLabel,
                                                progress = animatedProgress
                                            )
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
                                                    Text("Grant All Files Access (Direct Save)", fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                            }
                                            ToggleTile("Verify CrAU Manifest", "Check block sizes & operations before dump", payloadVerifyChecksum) { payloadVerifyChecksum = it }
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
                                                            activeSection = "payload"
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
                                        GlassCard(darkTheme = darkTheme) {
                                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                                SectionHeader("Presets & Search", Icons.Rounded.FilterList)
                                                OutlinedTextField(
                                                    value = payloadSearchQuery,
                                                    onValueChange = { payloadSearchQuery = it },
                                                    label = { Text("Search partitions (e.g. boot, vendor, system)") },
                                                    singleLine = true,
                                                    shape = CircleShape,
                                                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                                                    modifier = Modifier.fillMaxWidth()
                                                )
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
                                                        val fwSet = setOf("abl", "xbl", "xbl_config", "tz", "hyp", "aop", "modem", "dsp", "bluetooth", "keymaster", "preloader", "lk", "tee")
                                                        FilterChip(
                                                            selected = false,
                                                            onClick = { selectedPayloadPartitions = payloadInfo!!.partitions.map { it.name }.filter { fwSet.contains(it) }.toSet() },
                                                            label = { Text("Firmware") }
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
                                        val filtered = payloadInfo!!.partitions.filter {
                                            payloadSearchQuery.isBlank() || it.name.contains(payloadSearchQuery, ignoreCase = true)
                                        }
                                        GlassCard(darkTheme = darkTheme) {
                                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                                SectionHeader("Embedded Partitions (${filtered.size})", Icons.Rounded.ViewList)
                                                filtered.forEach { part ->
                                                    val isSelected = selectedPayloadPartitions.contains(part.name)
                                                    val mb = part.sizeBytes / (1024 * 1024)
                                                    Surface(
                                                        onClick = {
                                                            selectedPayloadPartitions = if (isSelected) selectedPayloadPartitions - part.name else selectedPayloadPartitions + part.name
                                                        },
                                                        shape = RoundedCornerShape(18.dp),
                                                        color = if (isSelected) cs.primaryContainer.copy(alpha = 0.85f) else cs.surfaceVariant.copy(alpha = 0.55f),
                                                        modifier = Modifier.fillMaxWidth()
                                                    ) {
                                                        Row(
                                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                                            horizontalArrangement = Arrangement.SpaceBetween,
                                                            verticalAlignment = Alignment.CenterVertically
                                                        ) {
                                                            Column(modifier = Modifier.weight(1f)) {
                                                                Text("${part.name}.img", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                                Text(if (mb > 0) "$mb MB • ${part.operations.size} ops" else "${part.sizeBytes / 1024} KB • ${part.operations.size} ops", fontSize = 14.sp, color = cs.onSurfaceVariant)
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

                            AppTab.SIDELOAD -> {
                                item {
                                    GlassCard(darkTheme = darkTheme) {
                                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                            SectionHeader("ADB Sideload (OTA .zip)", Icons.Rounded.SystemUpdate)
                                            Text(sideloadStatus, fontSize = 15.sp, color = cs.onSurfaceVariant, lineHeight = 20.sp)
                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                                OutlinedButton(
                                                    onClick = { sideloadPicker.launch(arrayOf("*/*")) },
                                                    shape = CircleShape,
                                                    modifier = Modifier.weight(1f).height(54.dp)
                                                ) {
                                                    Text(sideloadName, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                                Button(
                                                    enabled = !isBusy && connectedDevice != null && sideloadUri != null,
                                                    onClick = {
                                                        val dev = connectedDevice ?: return@Button
                                                        val detected = UsbConnectionHelper.findBestInterface(dev) ?: return@Button
                                                        val uri = sideloadUri ?: return@Button
                                                        scope.launch {
                                                            isBusy = true
                                                            activeSection = "sideload"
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
                                                                            activeTaskLabel = msg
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
                                                    Text("Sideload", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                        }
                                    }
                                }
                                item {
                                    SectionPreviewConsole(
                                        darkTheme = darkTheme,
                                        sectionTitle = "ADB Sideload",
                                        statusText = sideloadStatus,
                                        isBusy = isBusy && activeSection == "sideload",
                                        progress = if (activeSection == "sideload") animatedProgress else 0f,
                                        recentLogs = logs
                                    )
                                }
                            }

                            AppTab.TOOLS -> {
                                item {
                                    GlassCard(darkTheme = darkTheme) {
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
                                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                                    GridActionButton("Power Off", Icons.Rounded.PowerSettingsNew, Modifier.weight(1f)) { runQuickCommand("oem poweroff") }
                                                    GridActionButton("Scan USB", Icons.Rounded.Usb, Modifier.weight(1f)) { scanUsbDevices() }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            AppTab.CONSOLE -> {
                                item {
                                    GlassCard(darkTheme = darkTheme) {
                                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            SectionHeader("Command Runner & Pickers", Icons.Rounded.Terminal)
                                            InlineProgressPreview(
                                                visible = isBusy && activeSection == "console",
                                                label = activeTaskLabel,
                                                progress = animatedProgress
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                                FilledTonalButton(
                                                    onClick = { consoleImgPicker.launch(arrayOf("*/*")) },
                                                    shape = CircleShape,
                                                    modifier = Modifier.weight(1f).height(48.dp)
                                                ) {
                                                    Icon(Icons.Rounded.Memory, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("Pick .img", fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                                }
                                                FilledTonalButton(
                                                    onClick = { consoleSideloadPicker.launch(arrayOf("*/*")) },
                                                    shape = CircleShape,
                                                    modifier = Modifier.weight(1f).height(48.dp)
                                                ) {
                                                    Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("Pick OTA", fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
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
                                                                activeSection = "console"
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
                                                                activeSection = "console"
                                                                activeTaskLabel = "Flashing $part..."
                                                                safeStartService(context)
                                                                withContext(Dispatchers.IO) {
                                                                    val conn = usbManager.openDevice(dev)
                                                                    if (conn != null && conn.claimInterface(detected.usbInterface, true)) {
                                                                        val client = FastbootUsbClient(conn, detected.usbInterface)
                                                                        val size = resolveFileSize(context, uri)
                                                                        flashPartitionSmart(client, part, uri, size) { p ->
                                                                            rawProgress = p
                                                                        }.onSuccess { actualPart ->
                                                                            appendLog("OKAY: Flashed $actualPart!")
                                                                        }.onFailure { err ->
                                                                            appendLog("FAIL: ${err.message}")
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
                                    GlassCard(darkTheme = darkTheme) {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    Box(modifier = Modifier.size(9.dp).clip(CircleShape).background(cs.tertiary))
                                                    Text("TELEMETRY LOG", color = cs.onSurfaceVariant, fontWeight = FontWeight.Bold, fontSize = 15.sp, letterSpacing = 1.sp)
                                                }
                                                Row {
                                                    TextButton(onClick = { logs = listOf("Console cleared.") }) {
                                                        Text("Clear", color = cs.onSurfaceVariant, fontSize = 15.sp)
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
                                                        Text("Export", color = cs.primary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                                    }
                                                }
                                            }
                                            logs.takeLast(32).forEach { line ->
                                                Text("› $line", color = cs.onSurface, fontSize = 15.sp, fontFamily = FontFamily.Monospace, lineHeight = 20.sp)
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
}

@Composable
private fun InlineProgressPreview(visible: Boolean, label: String, progress: Float) {
    val cs = MaterialTheme.colorScheme
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + expandVertically(spring(dampingRatio = 0.85f)),
        exit = fadeOut() + shrinkVertically()
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = cs.primaryContainer.copy(alpha = 0.72f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(label, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = cs.onPrimaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 8.dp))
                    Text("${(progress * 100).toInt()}%", fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = cs.onPrimaryContainer)
                }
                LinearProgressIndicator(
                    progress = { progress },
                    color = cs.primary,
                    trackColor = cs.surface.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth().height(7.dp).clip(CircleShape)
                )
            }
        }
    }
}

@Composable
private fun SectionPreviewConsole(
    darkTheme: Boolean,
    sectionTitle: String,
    statusText: String,
    isBusy: Boolean,
    progress: Float,
    recentLogs: List<String>
) {
    val cs = MaterialTheme.colorScheme
    GlassCard(darkTheme = darkTheme) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionHeader("$sectionTitle Preview & Console", Icons.Rounded.MonitorHeart)
                Text(
                    "${(progress * 100).toInt()}%",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = if (isBusy) cs.primary else cs.tertiary
                )
            }
            Text(statusText, fontSize = 15.sp, color = cs.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                color = cs.primary,
                trackColor = cs.surfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.fillMaxWidth().height(9.dp).clip(CircleShape)
            )
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = cs.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    recentLogs.takeLast(5).forEach { line ->
                        Text(
                            "› $line",
                            color = cs.onSurface,
                            fontSize = 14.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassCard(darkTheme: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(30.dp)
    val glassBg = if (darkTheme) Color(0xFF0F172A).copy(alpha = 0.62f) else Color.White.copy(alpha = 0.68f)
    val borderBrush = Brush.linearGradient(
        listOf(
            Color.White.copy(alpha = if (darkTheme) 0.24f else 0.72f),
            Color.White.copy(alpha = if (darkTheme) 0.05f else 0.22f)
        )
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(glassBg)
            .border(1.dp, borderBrush, shape)
            .padding(20.dp)
    ) {
        Column(content = content)
    }
}

@Composable
private fun LiquidGlassPill(darkTheme: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val glassBg = if (darkTheme) Color(0xFF0F172A).copy(alpha = 0.72f) else Color.White.copy(alpha = 0.76f)
    val borderColor = Color.White.copy(alpha = if (darkTheme) 0.22f else 0.75f)
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(glassBg)
            .border(1.dp, borderColor, CircleShape)
    ) {
        content()
    }
}

@Composable
private fun SlotSelectorRow(selectedSlot: String, onSelect: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        listOf("auto" to "Auto", "a" to "Slot A", "b" to "Slot B", "both" to "A & B").forEach { (key, label) ->
            FilterChip(
                selected = selectedSlot == key,
                onClick = { onSelect(key) },
                label = { Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun SectionHeader(title: String, icon: ImageVector) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        Text(
            title,
            fontSize = 18.sp,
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
            Text(label, color = Color.White.copy(alpha = 0.80f), fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(value, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    Surface(shape = RoundedCornerShape(18.dp), color = cs.surfaceVariant.copy(alpha = 0.58f), modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, fontSize = 14.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

@Composable
private fun GridActionButton(text: String, icon: ImageVector, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = cs.surfaceVariant.copy(alpha = 0.65f),
        modifier = modifier.height(54.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(icon, contentDescription = null, tint = cs.primary, modifier = Modifier.size(20.dp))
            Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
