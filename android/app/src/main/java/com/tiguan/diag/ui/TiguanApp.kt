package com.tiguan.diag.ui

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tiguan.diag.ClearResult
import com.tiguan.diag.ModuleInfo
import com.tiguan.diag.ReadResult
import com.tiguan.diag.protocol.DtcInfo
import com.tiguan.diag.protocol.PidValue
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

@Composable
fun TiguanApp() {
    val context = LocalContext.current
    val controller = remember { DiagController() }
    DisposableEffect(Unit) {
        onDispose { controller.dispose() }
    }
    var hasBt by remember { mutableStateOf(hasBluetoothPermission(context)) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasBt = hasBluetoothPermission(context)
    }
    LaunchedEffect(Unit) {
        if (!hasBt) permissionLauncher.launch(bluetoothPermissions())
    }
    var tab by remember { mutableStateOf(0) }

    Column(Modifier.fillMaxSize().background(Bg)) {
        Header()
        ConnectionCard(controller, context, hasBt) {
            permissionLauncher.launch(bluetoothPermissions())
        }
        StatusBlock(controller)
        val titles = listOf("Блоки", "Ошибки", "OBD-II", "Журнал")
        TabRow(selectedTabIndex = tab, containerColor = TopBar, contentColor = TextMain) {
            titles.forEachIndexed { index, title ->
                Tab(
                    selected = tab == index,
                    onClick = { tab = index },
                    text = {
                        Text(
                            title,
                            fontSize = 13.sp,
                            fontWeight = if (tab == index) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                        )
                    },
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                0 -> BlocksTab(controller)
                1 -> DtcsTab(controller)
                2 -> ObdTab(controller)
                else -> LogTab(controller, context)
            }
        }
    }
}

@Composable
private fun Header() {
    Row(
        Modifier.fillMaxWidth().background(TopBar).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Accent2),
            contentAlignment = Alignment.Center,
        ) {
            Text("T5N", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "Tiguan 5N · диагностика через ELM327",
                color = TextMain,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "VAG TP 2.0 / KWP2000 + OBD-II · 2009 · Bluetooth",
                color = Muted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatusPill(connected: Boolean) {
    val bg = if (connected) Color(0x293FB950) else Color(0x1F8B9BB0)
    val fg = if (connected) Color(0xFF6EE787) else Muted
    val border = if (connected) Color(0x663FB950) else Line
    Surface(color = bg, shape = RoundedCornerShape(99.dp), border = BorderStroke(1.dp, border)) {
        Text(
            if (connected) "подключено" else "не подключено",
            color = fg,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun Btn(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    primary: Boolean = false,
    danger: Boolean = false,
    icon: ImageVector? = null,
) {
    val pad = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
    val content: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(text, fontSize = 13.sp)
        }
    }
    if (primary) {
        Button(onClick = onClick, enabled = enabled, contentPadding = pad) { content() }
    } else {
        val colors = if (danger) ButtonDefaults.outlinedButtonColors(contentColor = BadRed) else ButtonDefaults.outlinedButtonColors()
        OutlinedButton(onClick = onClick, enabled = enabled, contentPadding = pad, colors = colors) { content() }
    }
}

@Composable
private fun LinkBtn(text: String, onClick: () -> Unit, enabled: Boolean = true, danger: Boolean = false) {
    val colors = if (danger) ButtonDefaults.textButtonColors(contentColor = BadRed) else ButtonDefaults.textButtonColors()
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        colors = colors,
    ) {
        Text(text, fontSize = 13.sp)
    }
}
@Composable
private fun ConnectionCard(
    c: DiagController,
    context: Context,
    hasBt: Boolean,
    requestPermission: () -> Unit,
) {
    var mode by remember { mutableStateOf("bt") }
    var devices by remember { mutableStateOf<List<BluetoothDevice>>(emptyList()) }
    var selected by remember { mutableStateOf<BluetoothDevice?>(null) }
    var refreshTick by remember { mutableStateOf(0) }

    LaunchedEffect(hasBt, refreshTick) {
        devices = if (hasBt) pairedBluetoothDevices(context) else emptyList()
        if (selected != null && devices.none { deviceAddress(it) == deviceAddress(selected!!) }) selected = null
        if (selected == null) {
            selected = devices.firstOrNull {
                val n = deviceName(it).uppercase(Locale.ROOT)
                n.contains("ELM") || n.contains("OBD") || n.contains("V-LINK") || n.contains("VAG") || n.contains("327")
            } ?: devices.firstOrNull()
        }
    }

    Surface(
        color = Panel,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPill(c.connected)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    if (c.connected) {
                        Text(
                            c.adapterDesc.ifEmpty { "Адаптер ELM327" },
                            color = TextMain,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val info = listOfNotNull(
                            c.version.takeIf { it.isNotEmpty() },
                            c.voltage?.let { "%.1f В".format(Locale.ROOT, it) },
                        ).joinToString(" · ").ifEmpty { "ELM327" }
                        Text(info, color = Muted, fontSize = 12.sp)
                    } else {
                        Text("Адаптер не подключён", color = Muted, fontSize = 13.sp)
                    }
                }
                if (c.connected) {
                    Spacer(Modifier.width(8.dp))
                    Btn("Отключиться", { c.disconnect() }, enabled = !c.busy)
                }
            }

            if (!c.connected) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (mode == "bt") {
                        Button(onClick = { mode = "bt" }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                            Text("Bluetooth", fontSize = 13.sp)
                        }
                        OutlinedButton(onClick = { mode = "demo" }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                            Text("Демо-режим", fontSize = 13.sp)
                        }
                    } else {
                        OutlinedButton(onClick = { mode = "bt" }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                            Text("Bluetooth", fontSize = 13.sp)
                        }
                        Button(onClick = { mode = "demo" }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                            Text("Демо-режим", fontSize = 13.sp)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))

                if (mode == "demo") {
                    Btn("Подключиться к симулятору", { c.connectMock() }, enabled = !c.busy, primary = true, icon = Icons.Default.PlayArrow)
                    Text(
                        "Виртуальный Tiguan 5N: 24 блока, ошибка 00562 в блоке 17 и OBD-II датчики двигателя. Удобно проверить приложение без машины.",
                        color = Muted,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                } else if (!hasBt) {
                    Btn("Разрешить доступ к Bluetooth", requestPermission, enabled = !c.busy, primary = true)
                    Text(
                        "Android 12+ спрашивает разрешение на доступ к сопряжённым Bluetooth-устройствам.",
                        color = Muted,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                } else {
                    if (devices.isEmpty()) {
                        Text(
                            "Сопряжённые устройства не найдены. Сопрягите ELM327 в настройках Bluetooth телефона (PIN 1234 или 0000), затем нажмите «Обновить».",
                            color = Muted,
                            fontSize = 12.sp,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            devices.forEach { d ->
                                Row(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                        .clickable { selected = d }
                                        .padding(vertical = 1.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(
                                        selected = selected != null && deviceAddress(selected!!) == deviceAddress(d),
                                        onClick = { selected = d },
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(deviceName(d), color = TextMain, fontSize = 14.sp)
                                        val addr = deviceAddress(d)
                                        if (addr.isNotEmpty()) {
                                            Text(addr, color = Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Btn(
                            "Подключиться",
                            { selected?.let { c.connectBluetooth(it) } },
                            enabled = !c.busy && selected != null,
                            primary = true,
                            icon = Icons.Default.Bluetooth,
                        )
                        Btn("Обновить", { refreshTick++ }, enabled = !c.busy, icon = Icons.Default.Refresh)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusBlock(c: DiagController) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
        if (c.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))
            Text(c.statusText.ifEmpty { "Выполняется…" }, color = Accent, fontSize = 12.sp)
        }
        val msg = c.message
        if (msg != null) {
            Spacer(Modifier.height(6.dp))
            Surface(
                color = Color(0xFF2A1716),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, Color(0xFF6B2B27)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFFB4AE), modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(msg, color = Color(0xFFFFB4AE), fontSize = 12.sp, modifier = Modifier.weight(1f))
                    LinkBtn("OK", { c.dismissMessage() })
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Вкладка «Блоки»
// ---------------------------------------------------------------------------

@Composable
private fun BlocksTab(c: DiagController) {
    val readByAddr = remember(c.readResults) { c.readResults.associateBy { it.addr } }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Surface(color = Panel, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Line)) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Btn("Найти блоки", { c.scan(false) }, enabled = !c.busy && c.connected, primary = true, icon = Icons.Default.Search)
                        Btn("Глубокий 01–7F", { c.scan(true) }, enabled = !c.busy && c.connected)
                    }
                    Text(
                        "Зажигание включено, двигатель можно не заводить. Поиск открывает канал TP 2.0 к каждому адресу блока VAG и закрывает его.",
                        color = Muted,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    if (!c.connected) {
                        Text("Сначала подключитесь к адаптеру выше.", color = WarnYellow, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
        if (c.modules.isEmpty()) {
            item {
                Text(
                    "Блоки ещё не найдены. Подключите адаптер, включите зажигание и нажмите «Найти блоки».",
                    color = Muted,
                    fontSize = 13.sp,
                )
            }
        } else {
            item {
                Text("Найдено блоков: ${c.modules.size}", color = Muted, fontSize = 12.sp)
            }
            items(c.modules, key = { it.addr }) { m ->
                ModuleRow(c, m, readByAddr[m.addr])
            }
        }
    }
}

@Composable
private fun ModuleRow(c: DiagController, m: ModuleInfo, r: ReadResult?) {
    Surface(color = Panel, shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Line)) {
        Column(Modifier.fillMaxWidth().padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    m.addrHex,
                    color = Accent,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Panel2).padding(horizontal = 6.dp, vertical = 2.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(m.name, color = TextMain, fontSize = 14.sp, modifier = Modifier.weight(1f))
                if (r != null && r.error == null) {
                    val n = r.dtcs.size
                    Text(
                        if (n > 0) "кодов: $n" else "чисто",
                        color = if (n > 0) BadRed else OkGreen,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            if (r?.error != null) {
                Text(r.error, color = BadRed, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
            if (r != null && r.dtcs.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                for (d in r.dtcs) {
                    Text(
                        "${d.vag} · ${d.title.ifEmpty { "код VAG" }}",
                        color = if (d.active) BadRed else WarnYellow,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                LinkBtn("Читать коды", { c.readModule(m.addr) }, enabled = !c.busy && c.connected)
                LinkBtn("Стереть", { c.clearModule(m.addr) }, enabled = !c.busy && c.connected, danger = true)
            }
        }
    }
}
// ---------------------------------------------------------------------------
// Вкладка «Ошибки»
// ---------------------------------------------------------------------------

@Composable
private fun DtcsTab(c: DiagController) {
    val results = c.readResults
    val clears = c.clearResults
    val withCodes = results.filter { it.dtcs.isNotEmpty() || it.error != null }
    val problems = results.flatMap { it.dtcs }
    val oil = problems.firstOrNull { it.vag == "00562" }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Surface(color = Panel, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Line)) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Btn("Прочитать ошибки всех блоков", { c.readAll() }, enabled = !c.busy && c.connected, primary = true, icon = Icons.Default.Search)
                    Spacer(Modifier.height(8.dp))
                    Btn("Стереть ошибки во всех блоках", { c.clearAll() }, enabled = !c.busy && c.connected, danger = true, icon = Icons.Default.Delete)
                    Text(
                        "Стирание удаляет историю неисправностей — сначала прочитайте коды. После стирания каждый блок перечитывается автоматически и видно, вернулась ли ошибка.",
                        color = Muted,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    if (!c.connected) {
                        Text("Сначала подключитесь к адаптеру выше.", color = WarnYellow, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }

        if (oil != null) {
            item { OilBanner(oil) }
        }

        if (results.isEmpty()) {
            item {
                Text(
                    "Нажмите «Прочитать ошибки всех блоков». Если блоки ещё не найдены, приложение сначала выполнит поиск.",
                    color = Muted,
                    fontSize = 13.sp,
                )
            }
        } else {
            item {
                Text(
                    "Проверено блоков: ${results.size} · с кодами: ${results.count { it.dtcs.isNotEmpty() }} · кодов: ${problems.size}",
                    color = Muted,
                    fontSize = 12.sp,
                )
            }
            if (withCodes.isEmpty()) {
                item {
                    Text("Ошибок не найдено — все блоки чистые.", color = OkGreen, fontSize = 14.sp)
                }
            }
            items(withCodes, key = { it.addr }) { r -> ResultCard(r) }
        }

        if (clears.isNotEmpty()) {
            item {
                Text(
                    "Результат стирания",
                    color = TextMain,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            items(clears, key = { "clear-${it.addr}" }) { cl -> ClearCard(cl) }
        }
    }
}

@Composable
private fun OilBanner(d: DtcInfo) {
    Surface(
        color = Color(0xFF2B2114),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, OilOrange),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = OilOrange, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    "${d.vag} · ${d.title.ifEmpty { "Датчик уровня и температуры масла" }}",
                    color = OilOrange,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                )
            }
            if (d.hint.isNotEmpty()) {
                Text(d.hint, color = TextMain, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

@Composable
private fun ResultCard(r: ReadResult) {
    Surface(color = Panel, shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Line)) {
        Column(Modifier.fillMaxWidth().padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    r.addrHex,
                    color = Accent,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Panel2).padding(horizontal = 6.dp, vertical = 2.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(r.name, color = TextMain, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            }
            if (r.error != null) {
                Text("Ошибка чтения: ${r.error}", color = BadRed, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
            if (r.dtcs.isEmpty() && r.error == null) {
                Text("Кодов нет", color = OkGreen, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
            for (d in r.dtcs) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        d.vag,
                        color = if (d.active) BadRed else WarnYellow,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                    )
                    if (d.sae != null) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            d.sae,
                            color = Muted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Panel2).padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                if (d.title.isNotEmpty()) {
                    Text(d.title, color = TextMain, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
                }
                if (d.statusFlags.isNotEmpty()) {
                    Text(d.statusFlags.joinToString(" · "), color = Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
                }
                if (d.hint.isNotEmpty()) {
                    Text(d.hint, color = TextMain.copy(alpha = 0.85f), fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
            if (r.truncated) {
                Text("Блок сообщил больше кодов, чем поместилось в ответ", color = WarnYellow, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
private fun ClearCard(cl: ClearResult) {
    Surface(color = Panel, shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Line)) {
        Column(Modifier.fillMaxWidth().padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(cl.addrHex, color = Accent, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                Spacer(Modifier.width(8.dp))
                Text(cl.name, color = TextMain, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text(
                    if (cl.ok) "стёрто" else "ошибка",
                    color = if (cl.ok) OkGreen else BadRed,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (cl.error != null) {
                Text(cl.error, color = BadRed, fontSize = 12.sp, modifier = Modifier.padding(top = 3.dp))
            }
            if (cl.ok) {
                if (cl.remainingError != null) {
                    Text("Повторное чтение: ${cl.remainingError}", color = WarnYellow, fontSize = 12.sp, modifier = Modifier.padding(top = 3.dp))
                } else if (cl.remaining.isEmpty()) {
                    Text("Контрольное чтение: кодов не осталось", color = OkGreen, fontSize = 12.sp, modifier = Modifier.padding(top = 3.dp))
                } else {
                    Text(
                        "Осталось кодов: ${cl.remaining.size} — " + cl.remaining.joinToString(", ") { it.vag },
                        color = BadRed,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
            }
        }
    }
}
// ---------------------------------------------------------------------------
// Вкладка «OBD-II и датчики»
// ---------------------------------------------------------------------------

@Composable
private fun ObdTab(c: DiagController) {
    var auto by remember { mutableStateOf(false) }

    LaunchedEffect(auto, c.connected) {
        if (auto) {
            while (true) {
                if (c.connected && !c.busy) c.obdPoll()
                delay(2500)
            }
        }
    }

    val poll = c.obd
    val dtcs = c.obdDtcs

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Surface(color = Panel, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Line)) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Btn("Опросить датчики", { c.obdPoll() }, enabled = !c.busy && c.connected, primary = true, icon = Icons.Default.PlayArrow)
                        Btn(if (auto) "Авто: вкл" else "Авто: выкл", { auto = !auto }, enabled = c.connected)
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Btn("Коды OBD", { c.obdReadDtcs() }, enabled = !c.busy && c.connected, icon = Icons.Default.Search)
                        Btn("Стереть коды (04)", { c.obdClear() }, enabled = !c.busy && c.connected, danger = true, icon = Icons.Default.Delete)
                    }
                    Text(
                        "VIN: ${poll?.vin ?: "не получен"}",
                        color = if (poll?.vin != null) TextMain else Muted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    if (auto) {
                        Text("Автообновление каждые 2,5 с", color = Accent, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                    if (!c.connected) {
                        Text("Сначала подключитесь к адаптеру выше.", color = WarnYellow, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }

        if (poll == null) {
            item {
                Text(
                    "Нажмите «Опросить датчики»: приложение прочитает поддерживаемые PID блока двигателя (обороты, температура ОЖ, температура масла PID 0x5C, напряжение и др.).",
                    color = Muted,
                    fontSize = 13.sp,
                )
            }
        } else {
            if (poll.values.isEmpty()) {
                item { Text("Блок двигателя не вернул значений PID. Проверьте зажигание и адаптер.", color = WarnYellow, fontSize = 13.sp) }
            } else {
                item {
                    Text(
                        "Поддерживается PID: ${poll.supported.size} · получено значений: ${poll.values.size}",
                        color = Muted,
                        fontSize = 12.sp,
                    )
                }
                items(poll.values, key = { it.pid }) { v -> PidRow(v) }
            }
        }

        if (dtcs != null) {
            item { DtcSummary("Сохранённые коды (режим 03)", dtcs.stored) }
            item { DtcSummary("Ожидающие коды (режим 07)", dtcs.pending) }
            item { DtcSummary("Постоянные коды (режим 0A)", dtcs.permanent) }
        }
        c.obdClearInfo?.let { info ->
            item { Text(info, color = Accent, fontSize = 12.sp) }
        }
        item {
            Text(
                "Режим 04 стирает коды только блока двигателя. Ошибка 00562 хранится в блоке 17 — стирайте её на вкладке «Ошибки» (TP 2.0 / KWP2000).",
                color = Muted,
                fontSize = 11.sp,
            )
        }
    }
}

private fun formatValue(v: Double): String {
    val rounded = v.roundToLong()
    return if (abs(v - rounded) < 0.05) rounded.toString() else "%.1f".format(Locale.ROOT, v)
}

@Composable
private fun PidRow(v: PidValue) {
    val oil = v.key == "oil_temp"
    Surface(
        color = if (oil) Color(0xFF2B2114) else Panel,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, if (oil) OilOrange else Line),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                v.title + if (oil) " · PID 0x5C" else "",
                color = if (oil) OilOrange else TextMain,
                fontSize = 13.sp,
                fontWeight = if (oil) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "${formatValue(v.value)} ${v.unit}",
                color = if (oil) OilOrange else TextMain,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
            )
        }
    }
}

@Composable
private fun DtcSummary(title: String, codes: List<String>) {
    Surface(color = Panel, shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Line)) {
        Column(Modifier.fillMaxWidth().padding(10.dp)) {
            Text(title, color = Muted, fontSize = 12.sp)
            Spacer(Modifier.height(4.dp))
            if (codes.isEmpty()) {
                Text("нет", color = OkGreen, fontSize = 13.sp)
            } else {
                Text(
                    codes.joinToString("   "),
                    color = BadRed,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Вкладка «Журнал»
// ---------------------------------------------------------------------------

@Composable
private fun LogTab(c: DiagController, context: Context) {
    val scroll = rememberScrollState()
    val shown = remember(c.logText) {
        val lines = c.logText.lines()
        if (lines.size > 1200) {
            "… показаны последние 1200 строк из ${lines.size} …\n" + lines.takeLast(1200).joinToString("\n")
        } else {
            c.logText
        }
    }
    LaunchedEffect(shown) {
        scroll.animateScrollTo(scroll.maxValue)
    }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Btn("Обновить", { c.refreshLog() }, icon = Icons.Default.Refresh)
            Btn("Очистить", { c.clearLog() }, enabled = c.logText.isNotEmpty(), danger = true, icon = Icons.Default.Delete)
            Btn("Поделиться", { shareLog(context, c.logText) }, enabled = c.logText.isNotEmpty(), icon = Icons.Default.Share)
        }
        Spacer(Modifier.height(8.dp))
        Surface(
            color = Panel,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, Line),
            modifier = Modifier.fillMaxWidth().weight(1f),
        ) {
            SelectionContainer {
                Text(
                    shown.ifEmpty { "Журнал пуст. Подключитесь к адаптеру — здесь появится обмен AT-командами и кадрами." },
                    color = if (c.logText.isEmpty()) Muted else TextMain,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(10.dp),
                )
            }
        }
    }
}

private fun shareLog(context: Context, text: String) {
    if (text.isEmpty()) return
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Tiguan Diag — журнал ELM327")
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(intent, "Отправить журнал"))
}