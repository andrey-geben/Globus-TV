package ru.andreygeben.vhssatclient.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private data class CameraDraft(
    val id: String = UUID.randomUUID().toString(),
    val originalId: String? = null,
    val number: String = "1",
    val name: String = "",
    val host: String = "",
    val port: String = "8899",
    val username: String = "",
    val password: String = "",
    val preferSubStream: Boolean = true,
    val profileName: String? = null,
    val rtspUrl: String? = null,
    val snapshotUrl: String? = null,
    val ptzUrl: String? = null,
    val eventsUrl: String? = null,
    val profileToken: String? = null,
    val ptzProfileToken: String? = null,
    val ptzSupported: Boolean = false
) {
    fun toConfig(): CameraConfig = CameraConfig(
        id = id,
        name = name.trim().ifBlank { "Камера ${number.toIntOrNull() ?: 1}" },
        number = number.toIntOrNull() ?: 1,
        host = host.trim().removePrefix("http://").removePrefix("https://").trimEnd('/').substringBefore('/'),
        onvifPort = port.toIntOrNull() ?: 8899,
        username = username.trim(),
        password = password,
        preferSubStream = preferSubStream,
        profileToken = profileToken,
        ptzProfileToken = ptzProfileToken,
        profileName = profileName,
        rtspUrl = rtspUrl,
        snapshotUrl = snapshotUrl,
        ptzUrl = ptzUrl,
        eventsUrl = eventsUrl,
        ptzSupported = ptzSupported,
        eventsEnabled = true
    )

    companion object {
        fun from(cam: CameraConfig): CameraDraft = CameraDraft(
            id = cam.id,
            originalId = cam.id,
            number = cam.number.toString(),
            name = cam.name,
            host = cam.host,
            port = cam.onvifPort.toString(),
            username = cam.username,
            password = cam.password,
            preferSubStream = cam.preferSubStream,
            profileName = cam.profileName,
            rtspUrl = cam.rtspUrl,
            snapshotUrl = cam.snapshotUrl,
            ptzUrl = cam.ptzUrl,
            eventsUrl = cam.eventsUrl,
            profileToken = cam.profileToken,
            ptzProfileToken = cam.ptzProfileToken,
            ptzSupported = cam.ptzSupported
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun CameraSettingsScreen(
    cameras: List<CameraConfig>,
    onCameras: (List<CameraConfig>) -> Unit,
    onTestAlert: (CameraConfig) -> Unit = {},
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf<CameraDraft?>(null) }
    var found by remember { mutableStateOf<List<OnvifDiscovered>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun applyResolved(source: CameraDraft, resolved: OnvifResolved): CameraDraft = source.copy(
        profileName = resolved.profileName,
        rtspUrl = resolved.rtspUrl,
        snapshotUrl = resolved.snapshotUrl,
        ptzUrl = resolved.ptzUrl,
        eventsUrl = resolved.eventsUrl,
        profileToken = resolved.profileToken,
        ptzProfileToken = resolved.ptzProfileToken,
        ptzSupported = resolved.ptzSupported
    )

    fun resolveDraft(source: CameraDraft, onDone: (CameraDraft) -> Unit) {
        if (busy) return
        val config = source.toConfig()
        if (config.host.isBlank()) {
            message = "Укажите IP или имя камеры"
            return
        }
        busy = true
        message = "Проверяю ONVIF…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { OnvifClient.resolve(config) }
            result.onSuccess { resolved ->
                val next = applyResolved(source, resolved)
                onDone(next)
                message = "ONVIF OK · профиль ${resolved.profileName} · PTZ: ${if (resolved.ptzSupported) "да" else "нет"} · " +
                    "события: ${if (!resolved.eventsUrl.isNullOrBlank()) "есть" else "нет"}"
            }.onFailure { error ->
                message = "ONVIF не ответил: ${error.message ?: "проверьте адрес, порт, логин и пароль"}"
            }
            busy = false
        }
    }

    fun saveDraft(source: CameraDraft) {
        if (busy) return
        val number = source.number.toIntOrNull()
        if (number == null || number !in 1..9) {
            message = "Номер камеры на пульте — от 1 до 9"
            return
        }
        if (cameras.any { it.number == number && it.id != source.originalId && it.id != source.id }) {
            message = "Номер $number уже занят другой камерой"
            return
        }
        val config = source.toConfig()
        if (config.host.isBlank()) {
            message = "Укажите IP или имя камеры"
            return
        }
        busy = true
        message = "Сохраняю и проверяю ONVIF…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { OnvifClient.resolve(config) }
            result.onSuccess { resolved ->
                val saved = applyResolved(source, resolved).toConfig().copy(resolvedAt = System.currentTimeMillis())
                onCameras((cameras.filter { it.id != saved.id } + saved).sortedBy { it.number })
                busy = false
                draft = null
                message = "Камера №${saved.number} «${saved.name}» сохранена"
            }.onFailure { error ->
                busy = false
                message = "Не удалось проверить камеру: ${error.message ?: "ONVIF не ответил"}"
            }
        }
    }

    BackHandler(enabled = draft != null) {
        if (!busy) {
            draft = null
            message = null
        }
    }
    BackHandler(enabled = draft == null) {
        if (!busy) onClose()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(VhsColors.BackgroundDeep, VhsColors.Background, Color(0xFF050D14))))
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 42.dp, vertical = 24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Камеры",
                        style = MaterialTheme.typography.headlineMedium.copy(fontSize = 32.sp, fontWeight = FontWeight.Bold),
                        color = VhsColors.TextPrimary
                    )
                    Text(
                        "ONVIF · RTSP · PTZ · события движения · окно поверх канала",
                        style = MaterialTheme.typography.bodyLarge,
                        color = VhsColors.TextSecondary
                    )
                }
                if (draft == null) {
                    Button(onClick = { if (!busy) onClose() }) { Text("← К каналам") }
                }
            }
            Spacer(Modifier.height(10.dp))
            message?.let {
                Text(
                    it,
                    color = if (busy) VhsColors.BlueSoft else VhsColors.Amber,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(VhsColors.Surface.copy(alpha = 0.9f))
                        .border(1.dp, VhsColors.Blue.copy(alpha = 0.25f), RoundedCornerShape(10.dp))
                        .padding(13.dp)
                )
                Spacer(Modifier.height(8.dp))
            }
            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = VhsColors.Blue, strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Подождите…", color = VhsColors.BlueSoft, style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(6.dp))
            }

            val editing = draft
            if (editing == null) {
                val nextNumber = (1..9).firstOrNull { n -> cameras.none { it.number == n } } ?: 1
                Text(
                    "В плеере цифры 1–9 открывают камеру с этим номером в окне поверх эфира. OK — увеличить окно, стрелки — PTZ, Back — закрыть. " +
                        "События ONVIF показываются только коротким уведомлением и окно сами не открывают.",
                    color = VhsColors.TextSecondary,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp)
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = {
                            if (!busy) {
                                draft = CameraDraft(number = nextNumber.toString())
                                found = emptyList()
                                message = null
                            }
                        },
                        enabled = !busy && cameras.size < 9
                    ) { Text("＋ Добавить камеру") }
                    Button(
                        onClick = {
                            if (!busy) {
                                busy = true
                                message = "Ищу ONVIF-камеры в локальной сети…"
                                scope.launch {
                                    val devices = withContext(Dispatchers.IO) { OnvifClient.discover(context) }
                                    found = devices
                                    busy = false
                                    if (devices.isNotEmpty()) {
                                        val d = devices.first()
                                        draft = CameraDraft(
                                            number = nextNumber.toString(),
                                            name = d.name.takeIf { it != d.host && !it.startsWith("http") } ?: "",
                                            host = d.host,
                                            port = d.port.toString()
                                        )
                                        found = emptyList()
                                        message = if (devices.size > 1) {
                                            "Найдено ONVIF-устройств: ${devices.size}. Подставлено первое — проверьте адрес."
                                        } else {
                                            null
                                        }
                                    } else {
                                        message = "ONVIF-камеры не найдены. Добавьте камеру вручную по IP."
                                    }
                                }
                            }
                        },
                        enabled = !busy
                    ) { Text("Найти ONVIF") }
                    if (cameras.isNotEmpty()) {
                        Button(
                            onClick = { if (!busy) onTestAlert(cameras.first()) },
                            enabled = !busy
                        ) { Text("Проверить уведомление") }
                    }
                }
                if (found.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    found.forEach { d ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(VhsColors.Surface.copy(alpha = 0.85f))
                                .border(1.dp, VhsColors.Teal.copy(alpha = 0.3f), RoundedCornerShape(11.dp))
                                .clickable(enabled = !busy) {
                                    draft = CameraDraft(
                                        number = nextNumber.toString(),
                                        name = d.name.takeIf { it != d.host && !it.startsWith("http") } ?: "",
                                        host = d.host,
                                        port = d.port.toString()
                                    )
                                    message = null
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(d.name, color = VhsColors.TextPrimary, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${d.host}:${d.port}", color = VhsColors.BlueSoft, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (cameras.isEmpty()) {
                    Text(
                        "Камеры ещё не добавлены. Нажмите «Добавить камеру» и введите ONVIF-адрес, логин и пароль.",
                        color = VhsColors.TextMuted,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(VhsColors.Surface.copy(alpha = 0.65f))
                            .padding(18.dp)
                    )
                } else {
                    cameras.forEach { cam ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Brush.horizontalGradient(listOf(VhsColors.SurfaceRaised, VhsColors.Surface)))
                                .border(1.dp, VhsColors.Blue.copy(alpha = 0.24f), RoundedCornerShape(12.dp))
                                .clickable(enabled = !busy) {
                                    draft = CameraDraft.from(cam)
                                    message = null
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.size(46.dp).clip(CircleShape).background(VhsColors.Blue.copy(alpha = 0.18f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(cam.number.toString(), color = VhsColors.BlueSoft, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(cam.name, color = VhsColors.TextPrimary, style = MaterialTheme.typography.titleMedium.copy(fontSize = 19.sp, fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${cam.host}:${cam.onvifPort} · ${cam.profileName ?: "профиль не определён"} · " +
                                        "PTZ ${if (cam.ptzSupported) "✓" else "—"} · события ${if (!cam.eventsUrl.isNullOrBlank()) "✓" else "—"}",
                                    color = VhsColors.TextSecondary,
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Text("Изменить", color = VhsColors.BlueSoft, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            } else {
                Text(
                    if (editing.originalId == null) "Новая камера" else "Камера №${editing.number}",
                    color = VhsColors.TextPrimary,
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    "Поля можно заполнить пультом (Gboard) или мышью. После «Сохранить» адреса RTSP и снимка будут получены через ONVIF автоматически.",
                    color = VhsColors.TextSecondary,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 3.dp, bottom = 6.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Box(Modifier.weight(0.22f)) {
                        CameraInput("Номер на пульте (1–9)", editing.number, numeric = true) { v ->
                            draft = editing.copy(number = v.filter(Char::isDigit).take(1))
                        }
                    }
                    Box(Modifier.weight(0.78f)) {
                        CameraInput("Название (например, 4 этаж)", editing.name) { v -> draft = editing.copy(name = v) }
                    }
                }
                CameraInput("IP или хост камеры", editing.host) { v -> draft = editing.copy(host = v) }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Box(Modifier.weight(0.34f)) {
                        CameraInput("Порт ONVIF", editing.port, numeric = true) { v ->
                            draft = editing.copy(port = v.filter(Char::isDigit).take(5))
                        }
                    }
                    Box(Modifier.weight(0.66f)) {
                        CameraInput("Логин ONVIF", editing.username) { v -> draft = editing.copy(username = v) }
                    }
                }
                CameraInput("Пароль ONVIF", editing.password, password = true) { v -> draft = editing.copy(password = v) }
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = {
                        if (!busy) {
                            draft = editing.copy(
                                preferSubStream = !editing.preferSubStream,
                                profileName = null,
                                rtspUrl = null,
                                snapshotUrl = null
                            )
                        }
                    }) { Text(if (editing.preferSubStream) "Поток: субпоток (рекомендуется)" else "Поток: основной") }
                    Button(
                        onClick = { resolveDraft(editing) { next -> draft = next } },
                        enabled = !busy && editing.host.isNotBlank()
                    ) { Text("Проверить ONVIF") }
                    Button(
                        onClick = { saveDraft(editing) },
                        enabled = !busy && editing.host.isNotBlank()
                    ) { Text("Сохранить") }
                }
                editing.profileName?.let { profile ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Профиль ONVIF: $profile · PTZ ${if (editing.ptzSupported) "поддерживается" else "не найден"} · события ${if (!editing.eventsUrl.isNullOrBlank()) "поддерживаются" else "не найдены"}",
                        color = VhsColors.Teal,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = {
                        if (!busy) {
                            draft = null
                            message = null
                        }
                    }) { Text("Отмена") }
                    if (editing.originalId != null) {
                        Button(
                            onClick = {
                                if (!busy) {
                                    onCameras(cameras.filter { it.id != editing.originalId })
                                    draft = null
                                    message = "Камера удалена"
                                }
                            },
                            enabled = !busy
                        ) { Text("Удалить камеру") }
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraInput(
    label: String,
    value: String,
    password: Boolean = false,
    numeric: Boolean = false,
    onChange: (String) -> Unit
) {
    var revealed by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, color = VhsColors.TextSecondary, style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(3.dp))
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = TextStyle(color = VhsColors.TextPrimary, fontSize = 19.sp),
            cursorBrush = SolidColor(VhsColors.Blue),
            visualTransformation = if (password && !revealed) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(VhsColors.Surface.copy(alpha = 0.92f))
                .border(1.dp, VhsColors.Blue.copy(alpha = 0.32f), RoundedCornerShape(9.dp))
                .padding(horizontal = 13.dp, vertical = 11.dp),
            decorationBox = { inner ->
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (value.isBlank()) Text(" ", color = VhsColors.TextMuted)
                        inner()
                    }
                    if (password) {
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(VhsColors.Blue.copy(alpha = 0.16f))
                                .clickable { revealed = !revealed }
                                .padding(horizontal = 9.dp, vertical = 6.dp)
                        ) {
                            Text(
                                if (revealed) "СКРЫТЬ" else "ПОКАЗАТЬ",
                                color = VhsColors.BlueSoft,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            )
                        }
                    }
                }
            }
        )
    }
}
