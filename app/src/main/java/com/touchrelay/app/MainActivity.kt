package com.touchrelay.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.util.Locale

data class RelayConfig(
    val profileName: String = "Плавный",
    val gain: Float = 1.15f,
    val gainX: Float = 1.15f,
    val gainY: Float = 1.15f,
    val noiseCutoff: Float = 2f,
    val deadzone: Float = 0f,
    val predictMs: Float = 0f,
    val axisSnap: Float = 0f,
    val snapDelayMs: Float = 0f,
    val straighten: Float = 0f,
    val knee: Float = 15f,
    val kaccel: Float = 0f,
    val punch: Float = 0f,
    val maxSpeed: Float = 400f,
    val palmReject: Float = 60f,
    val timeoutSec: Float = 60f
) {
    fun toConfFileText(): String = buildString {
        appendLine(String.format(Locale.US, "gain %.4f", gain))
        appendLine(String.format(Locale.US, "gain_x %.4f", gainX))
        appendLine(String.format(Locale.US, "gain_y %.4f", gainY))
        appendLine(String.format(Locale.US, "noise_cutoff %.2f", noiseCutoff))
        appendLine(String.format(Locale.US, "deadzone %.2f", deadzone))
        appendLine(String.format(Locale.US, "predict_ms %.2f", predictMs))
        appendLine(String.format(Locale.US, "axis_snap %.2f", axisSnap))
        appendLine(String.format(Locale.US, "snap_delay_ms %.0f", snapDelayMs))
        appendLine(String.format(Locale.US, "straighten %.2f", straighten))
        appendLine(String.format(Locale.US, "knee %.2f", knee))
        appendLine(String.format(Locale.US, "kaccel %.4f", kaccel))
        appendLine(String.format(Locale.US, "punch %.4f", punch))
        appendLine(String.format(Locale.US, "max_speed %.1f", maxSpeed))
        appendLine(String.format(Locale.US, "palm_reject %.0f", palmReject))
        appendLine(String.format(Locale.US, "timeout_sec %.0f", timeoutSec))
    }
}

val PRESET_PROFILES = listOf(
    RelayConfig("Плавный", gain = 1.15f, gainX = 1.15f, gainY = 1.15f, noiseCutoff = 2f),
    RelayConfig("ROG", gain = 1.35f, gainX = 1.35f, gainY = 1.30f, predictMs = 6f, punch = 0.25f, kaccel = 0.12f),
    RelayConfig("RedMagic", gain = 1.45f, gainX = 1.45f, gainY = 1.40f, predictMs = 8f, punch = 0.35f, noiseCutoff = 1f),
    RelayConfig("BlackShark", gain = 1.30f, gainX = 1.35f, gainY = 1.25f, punch = 0.30f, straighten = 15f),
    RelayConfig("S10", gain = 1.10f, gainX = 1.10f, gainY = 1.10f, noiseCutoff = 3f, straighten = 10f),
    RelayConfig("Sharp", gain = 1.50f, gainX = 1.50f, gainY = 1.50f, noiseCutoff = 0f, predictMs = 10f, punch = 0.40f),
    RelayConfig("Axis", gain = 1.20f, gainX = 1.25f, gainY = 1.05f, axisSnap = 45f, snapDelayMs = 40f, straighten = 35f),
    RelayConfig("Stable", gain = 1.05f, gainX = 1.05f, gainY = 1.05f, noiseCutoff = 5f, deadzone = 3f, straighten = 25f),
    RelayConfig("Pure", gain = 1.00f, gainX = 1.00f, gainY = 1.00f, noiseCutoff = 0f),
    RelayConfig("Stock", gain = 1.00f, gainX = 1.00f, gainY = 1.00f, noiseCutoff = 2f)
)

object ConfigStorage {
    private const val PREFS_NAME = "touchrelay_prefs"

    fun save(context: Context, cfg: RelayConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().apply {
            putString("profileName", cfg.profileName)
            putFloat("gain", cfg.gain)
            putFloat("gainX", cfg.gainX)
            putFloat("gainY", cfg.gainY)
            putFloat("noiseCutoff", cfg.noiseCutoff)
            putFloat("deadzone", cfg.deadzone)
            putFloat("predictMs", cfg.predictMs)
            putFloat("axisSnap", cfg.axisSnap)
            putFloat("snapDelayMs", cfg.snapDelayMs)
            putFloat("straighten", cfg.straighten)
            putFloat("knee", cfg.knee)
            putFloat("kaccel", cfg.kaccel)
            putFloat("punch", cfg.punch)
            putFloat("maxSpeed", cfg.maxSpeed)
            putFloat("palmReject", cfg.palmReject)
            putFloat("timeoutSec", cfg.timeoutSec)
            apply()
        }
    }

    fun load(context: Context): RelayConfig {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val def = PRESET_PROFILES.first()
        return RelayConfig(
            profileName = p.getString("profileName", def.profileName) ?: def.profileName,
            gain = p.getFloat("gain", def.gain),
            gainX = p.getFloat("gainX", def.gainX),
            gainY = p.getFloat("gainY", def.gainY),
            noiseCutoff = p.getFloat("noiseCutoff", def.noiseCutoff),
            deadzone = p.getFloat("deadzone", def.deadzone),
            predictMs = p.getFloat("predictMs", def.predictMs),
            axisSnap = p.getFloat("axisSnap", def.axisSnap),
            snapDelayMs = p.getFloat("snapDelayMs", def.snapDelayMs),
            straighten = p.getFloat("straighten", def.straighten),
            knee = p.getFloat("knee", def.knee),
            kaccel = p.getFloat("kaccel", def.kaccel),
            punch = p.getFloat("punch", def.punch),
            maxSpeed = p.getFloat("maxSpeed", def.maxSpeed),
            palmReject = p.getFloat("palmReject", def.palmReject),
            timeoutSec = p.getFloat("timeoutSec", def.timeoutSec)
        )
    }
}

object RootController {
    private const val CONF_PATH = "/data/local/tmp/trelay.conf"

    private fun runSu(cmd: String): Boolean {
        return try {
            val proc = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
            proc.waitFor() == 0
        } catch (_: Exception) {
            false
        }
    }

    fun applyConfig(cfg: RelayConfig, reloadDaemon: Boolean): Boolean {
        val escaped = cfg.toConfFileText().replace("'", "'\\''")
        val writeOk = runSu("printf '%s' '$escaped' > $CONF_PATH && chmod 0644 $CONF_PATH")
        if (writeOk && reloadDaemon) {
            runSu("pkill -USR1 -f libtouchrelayd.so || true")
        }
        return writeOk
    }

    fun startDaemon(context: Context, cfg: RelayConfig): Boolean {
        applyConfig(cfg, reloadDaemon = false)
        val binPath = "${context.applicationInfo.nativeLibraryDir}/libtouchrelayd.so"
        return runSu(
            "pkill -TERM -f libtouchrelayd.so || true; " +
                "chmod 0755 '$binPath'; " +
                "nohup '$binPath' '$CONF_PATH' >/data/local/tmp/trelay.log 2>&1 &"
        )
    }

    fun stopDaemon(): Boolean {
        return runSu("pkill -TERM -f libtouchrelayd.so || true")
    }

    fun isDaemonRunning(): Boolean {
        return runSu("pgrep -f libtouchrelayd.so >/dev/null 2>&1")
    }
}

class OverlayService : Service() {
    private var windowManager: WindowManager? = null
    private var badgeView: TextView? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val tv = TextView(this).apply {
            text = "● Сенса работает"
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(24, 10, 24, 10)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC181A1F"))
                cornerRadius = 999f
            }
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 32
            y = 96
        }

        windowManager?.addView(tv, params)
        badgeView = tv
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val label = intent?.getStringExtra("label") ?: "Сенса работает"
        badgeView?.text = "● $label"
        return START_STICKY
    }

    override fun onDestroy() {
        badgeView?.let {
            try {
                windowManager?.removeView(it)
            } catch (_: Exception) {
            }
        }
        badgeView = null
        super.onDestroy()
    }

    private fun startForegroundNotification() {
        val channelId = "touchrelay_overlay"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(channelId, "TouchRelay Overlay", NotificationManager.IMPORTANCE_LOW)
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
                .setContentTitle("TouchRelay v4")
                .setContentText("Индикатор активен")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("TouchRelay v4")
                .setContentText("Индикатор активен")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .build()
        }
        startForeground(104, notif)
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TouchRelayApp()
            }
        }
    }
}

fun formatDurationLabel(totalSec: Int): String {
    if (totalSec <= 0) return "Без таймера"
    val mins = totalSec / 60
    val secs = totalSec % 60
    return if (mins > 0 && secs > 0) "${mins} мин ${secs} с"
    else if (mins > 0) "${mins} мин"
    else "${secs} сек"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TouchRelayApp() {
    val context = LocalContext.current
    var bottomTab by remember { mutableIntStateOf(2) }
    var topMode by remember { mutableIntStateOf(0) }
    var overlayActive by remember { mutableStateOf(false) }
    var daemonActive by remember { mutableStateOf(RootController.isDaemonRunning()) }
    var remainingSec by remember { mutableIntStateOf(0) }
    var showMoreSheet by remember { mutableStateOf(false) }
    var cfg by remember { mutableStateOf(ConfigStorage.load(context)) }
    var statusText by remember { mutableStateOf("Значения сохранены на телефоне с прошлого раза.") }

    // Фоновая синхронизация статуса демона и обратного отсчёта защитного таймера
    LaunchedEffect(daemonActive, cfg.timeoutSec) {
        while (daemonActive) {
            delay(1000L)
            val alive = RootController.isDaemonRunning()
            if (!alive) {
                daemonActive = false
                remainingSec = 0
                statusText = "Демон остановлен (таймер или выход), тач возвращён"
                if (overlayActive) {
                    overlayActive = false
                    context.stopService(Intent(context, OverlayService::class.java))
                }
            } else if (remainingSec > 0) {
                remainingSec -= 1
            }
        }
    }

    fun pushConfig(updated: RelayConfig) {
        cfg = updated
        ConfigStorage.save(context, updated)
        if (daemonActive) {
            remainingSec = updated.timeoutSec.toInt()
        }
        val ok = RootController.applyConfig(updated, reloadDaemon = daemonActive)
        statusText = if (ok) "Конфиг обновлён (${updated.profileName})" else "Ошибка записи конфига (нужен root)"
        if (overlayActive) {
            context.startService(
                Intent(context, OverlayService::class.java).putExtra("label", "Сенса работает • ${updated.profileName}")
            )
        }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = bottomTab == 0,
                    onClick = { bottomTab = 0 },
                    icon = { Icon(Icons.Default.Home, contentDescription = null) },
                    label = { Text("Меню") }
                )
                NavigationBarItem(
                    selected = bottomTab == 1,
                    onClick = { bottomTab = 1 },
                    icon = { Icon(Icons.Default.Info, contentDescription = null) },
                    label = { Text("ИНФО") }
                )
                NavigationBarItem(
                    selected = bottomTab == 2,
                    onClick = { bottomTab = 2 },
                    icon = { Icon(Icons.Default.Schedule, contentDescription = null) },
                    label = { Text("Сенса") }
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (bottomTab == 1) {
                Surface(shape = RoundedCornerShape(20.dp), tonalElevation = 2.dp) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("TouchRelay v4 (Root)", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text("Перехват /dev/input/event* и вывод в uinput-touchrelay TouchScreen.")
                        Text("Встроенный C++ watchdog автоматически снимает захват экрана по истечении таймера.")
                        Text("Путь конфига: /data/local/tmp/trelay.conf")
                        Text("Лог демона: /data/local/tmp/trelay.log")
                    }
                }
                return@Column
            }

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = topMode == 0,
                    onClick = { topMode = 0 },
                    shape = SegmentedButtonDefaults.itemShape(0, 2)
                ) { Text("ЗАПУСК") }
                SegmentedButton(
                    selected = topMode == 1,
                    onClick = { topMode = 1 },
                    shape = SegmentedButtonDefaults.itemShape(1, 2)
                ) { Text("НАСТРОЙКИ") }
            }

            if (topMode == 0) {
                Surface(shape = RoundedCornerShape(20.dp), tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Управление демоном", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        val statusLine = when {
                            daemonActive && remainingSec > 0 -> "Статус: запущен • авто-стоп через ${formatDurationLabel(remainingSec)}"
                            daemonActive -> "Статус: запущен • без таймера"
                            else -> "Статус: остановлен"
                        }
                        Text(statusLine, style = MaterialTheme.typography.bodyMedium)

                        // Ползунок времени работы (Watchdog)
                        val minutesVal = cfg.timeoutSec / 60f
                        val secondsVal = cfg.timeoutSec % 60f

                        ParamSlider(
                            title = "Время работы (минуты)",
                            subtitle = "Через сколько минут виртуальный тач автоматически отключится",
                            value = kotlin.math.floor(minutesVal),
                            range = 0f..60f,
                            format = "%.0f мин"
                        ) { newMins ->
                            val total = (newMins * 60f) + secondsVal
                            pushConfig(cfg.copy(timeoutSec = total))
                        }

                        ParamSlider(
                            title = "Время работы (секунды)",
                            subtitle = "Точная настройка секунд (удобно для теста 10–30 сек)",
                            value = secondsVal,
                            range = 0f..55f,
                            format = "%.0f с"
                        ) { newSecs ->
                            val total = (kotlin.math.floor(minutesVal) * 60f) + newSecs
                            pushConfig(cfg.copy(timeoutSec = total))
                        }

                        Text(
                            text = "Итоговый таймер: ${formatDurationLabel(cfg.timeoutSec.toInt())}" +
                                if (cfg.timeoutSec.toInt() == 0) " (осторожно: отключать только вручную)" else "",
                            style = MaterialTheme.typography.bodySmall
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                onClick = {
                                    val started = RootController.startDaemon(context, cfg)
                                    daemonActive = started
                                    remainingSec = if (started) cfg.timeoutSec.toInt() else 0
                                    statusText = if (started) {
                                        "Демон запущен (${formatDurationLabel(cfg.timeoutSec.toInt())})"
                                    } else {
                                        "Не удалось запустить от root"
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("Запустить") }

                            OutlinedButton(
                                onClick = {
                                    RootController.stopDaemon()
                                    daemonActive = false
                                    remainingSec = 0
                                    statusText = "Демон остановлен, тач возвращён"
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("Остановить") }
                        }
                    }
                }
            }

            Surface(shape = RoundedCornerShape(20.dp), tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Индикатор на экране", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text("Показывать оверлей «сенса работает» поверх игр.", style = MaterialTheme.typography.bodySmall)
                    Button(
                        onClick = {
                            if (!Settings.canDrawOverlays(context)) {
                                context.startActivity(
                                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                                )
                                return@Button
                            }
                            overlayActive = !overlayActive
                            val intent = Intent(context, OverlayService::class.java)
                                .putExtra("label", "Сенса работает • ${cfg.profileName}")
                            if (overlayActive) context.startService(intent) else context.stopService(intent)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (overlayActive) "Выключить индикатор" else "Включить индикатор")
                    }
                }
            }

            Surface(shape = RoundedCornerShape(20.dp), tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("НАСТРОЙКА НАБОРА", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("${cfg.profileName.uppercase(Locale.ROOT)}. $statusText", style = MaterialTheme.typography.bodySmall)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PRESET_PROFILES.forEach { preset ->
                            FilterChip(
                                selected = cfg.profileName == preset.profileName,
                                onClick = { pushConfig(preset.copy(timeoutSec = cfg.timeoutSec)) },
                                label = { Text(preset.profileName, maxLines = 1) }
                            )
                        }
                    }

                    Text("ОСТРОТА", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("Насколько резко реагирует прицел.", style = MaterialTheme.typography.bodySmall)

                    ParamSlider("Резкость", "Больше — чувствительнее, но дрожит прицел", cfg.gain, 0.5f..3.0f, "%.2f") {
                        pushConfig(cfg.copy(gain = it))
                    }
                    ParamSlider("Влево-вправо", "Только горизонталь — прицел по врагам в стороне", cfg.gainX, 0.5f..3.0f, "%.2f") {
                        pushConfig(cfg.copy(gainX = it))
                    }
                    ParamSlider("Вверх-вниз", "Только вертикаль — прицел по земле и вверх", cfg.gainY, 0.5f..3.0f, "%.2f") {
                        pushConfig(cfg.copy(gainY = it))
                    }

                    Text("ТОЧНОСТЬ", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("Убирает дрожание, задержку и мёртвую зону.", style = MaterialTheme.typography.bodySmall)

                    ParamSlider("Отсечка шума", "Игнорирует микродвижения пальца — меньше дребезга", cfg.noiseCutoff, 0f..10f, "%.0f") {
                        pushConfig(cfg.copy(noiseCutoff = it))
                    }
                    ParamSlider("Мёртвая зона", "Маленькие движения не двигают прицел вообще", cfg.deadzone, 0f..25f, "%.0f") {
                        pushConfig(cfg.copy(deadzone = it))
                    }
                    ParamSlider("Упреждение", "Прицел ведёт цель — попадать легче", cfg.predictMs, 0f..25f, "%.0f") {
                        pushConfig(cfg.copy(predictMs = it))
                    }

                    Text("ПРИЛИПАНИЕ", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("Прицел держится на линиях и углах.", style = MaterialTheme.typography.bodySmall)

                    ParamSlider("Прилипание к осям", "Притягивает прицел к горизонтали и вертикали", cfg.axisSnap, 0f..100f, "%.0f") {
                        pushConfig(cfg.copy(axisSnap = it))
                    }
                    ParamSlider("Через сколько липнуть", "Сколько держать палец спокойно, чтобы включилось", cfg.snapDelayMs, 0f..500f, "%.0f") {
                        pushConfig(cfg.copy(snapDelayMs = it))
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        TextButton(onClick = { showMoreSheet = true }) { Text("Ещё настройки") }
                        TextButton(onClick = { pushConfig(PRESET_PROFILES.first().copy(timeoutSec = cfg.timeoutSec)) }) { Text("Сбросить") }
                    }
                }
            }
        }
    }

    if (showMoreSheet) {
        ModalBottomSheet(onDismissRequest = { showMoreSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Ещё настройки (trelay v4)", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                ParamSlider("Выпрямление (straighten)", "Выравнивает дугу движения", cfg.straighten, 0f..100f, "%.0f") {
                    pushConfig(cfg.copy(straighten = it))
                }
                ParamSlider("Порог ускорения (knee)", "Скорость срабатывания ускорения", cfg.knee, 1f..80f, "%.0f") {
                    pushConfig(cfg.copy(knee = it))
                }
                ParamSlider("Ускорение (kaccel)", "Прибавка скорости на быстрых свайпах", cfg.kaccel, 0f..2f, "%.2f") {
                    pushConfig(cfg.copy(kaccel = it))
                }
                ParamSlider("Импульс (punch)", "Резкий подхват шага при резком движении", cfg.punch, 0f..1.5f, "%.2f") {
                    pushConfig(cfg.copy(punch = it))
                }
                ParamSlider("Лимит скорости (max_speed)", "Ограничение максимального скачка за тик", cfg.maxSpeed, 50f..1200f, "%.0f") {
                    pushConfig(cfg.copy(maxSpeed = it))
                }
                ParamSlider("Отсев ладони (palm)", "Игнорирует широкие касания", cfg.palmReject, 0f..300f, "%.0f") {
                    pushConfig(cfg.copy(palmReject = it))
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
fun ParamSlider(
    title: String,
    subtitle: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    format: String,
    onValueChangeFinished: (Float) -> Unit
) {
    var draft by remember(value) { mutableFloatStateOf(value) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, fontWeight = FontWeight.Medium)
            Surface(shape = RoundedCornerShape(8.dp), tonalElevation = 4.dp) {
                Text(
                    text = String.format(Locale.US, format, draft),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    fontSize = 12.sp
                )
            }
        }
        Slider(
            value = draft,
            onValueChange = { draft = it },
            onValueChangeFinished = { onValueChangeFinished(draft) },
            valueRange = range
        )
        Text(subtitle, style = MaterialTheme.typography.bodySmall)
    }
}
