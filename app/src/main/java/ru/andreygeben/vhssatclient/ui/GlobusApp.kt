package ru.andreygeben.vhssatclient.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.andreygeben.vhssatclient.data.Channel
import ru.andreygeben.vhssatclient.globus.*

private fun channelOf(index: Int, e: GlobusEntry, favorite: Boolean = false): Channel = Channel(
    id = index + 1, name = e.name, channelNumber = index + 1,
    sourceType = "iptv", running = e.alive == true, onDemand = false,
    logoUrl = e.logo, hlsEnabled = 1, health = when (e.alive) { true -> 1; false -> -1; null -> 0 },
    standaloneMode = true, healthDetail = e.healthDetail, favorite = favorite, groupTitle = e.group
)

private fun ambientChannel(item: GlobusAmbientItem, number: Int, favorite: Boolean): Channel = Channel(
    id = item.id, name = item.title, channelNumber = number,
    sourceType = "ambient", running = true, onDemand = false, hlsEnabled = 1, health = 1,
    standaloneMode = true, healthDetail = item.description, favorite = favorite,
    groupTitle = GlobusAmbient.GROUP
)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun GlobusApp() {
    val context = LocalContext.current.applicationContext
    val store = remember { GlobusStore(context) }
    val initialSources = remember { store.prepareSources() }
    var sources by remember { mutableStateOf(initialSources) }
    var selectedId by remember {
        mutableStateOf(store.selectedId()?.takeIf { id -> store.sources().any { it.id == id } }
            ?: store.sources().firstOrNull()?.id)
    }
    var entries by remember { mutableStateOf<List<GlobusEntry>>(emptyList()) }
    var selectedIndex by remember { mutableStateOf<Int?>(null) }
    var selectedAmbientId by remember { mutableStateOf<Int?>(null) }
    var customAmbient by remember {
        mutableStateOf(store.customAmbients().filter { java.io.File(it.path).isFile })
    }
    var showAmbientManager by remember { mutableStateOf(false) }
    var showSources by remember { mutableStateOf(sources.isEmpty()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableStateOf(0) }
    var introDone by remember { mutableStateOf(false) }
    var adultEnabled by remember { mutableStateOf(store.adultEnabled()) }
    var checking by remember { mutableStateOf(false) }
    var checkedCount by remember { mutableStateOf(0) }
    var hiddenDeadCount by remember { mutableStateOf(0) }
    var hiddenSilentCount by remember { mutableStateOf(0) }
    var favorites by remember { mutableStateOf<Set<String>>(emptySet()) }
    var lastFocusedChannelId by remember { mutableStateOf<Int?>(null) }
    var restoreChannelId by remember { mutableStateOf<Int?>(null) }
    var selectedGroup by remember { mutableStateOf("all") }
    val ambientItems = remember(customAmbient) {
        GlobusAmbient.items + customAmbient.map { GlobusAmbient.fromCustom(it) }
    }
    val cameraStore = remember { CameraStore(context) }
    var cameras by remember { mutableStateOf(cameraStore.loadAll()) }
    var showCameras by remember { mutableStateOf(false) }
    val cameraAlertFlow = remember { MutableSharedFlow<CameraAlert>(extraBufferCapacity = 16) }
    var cameraAlert by remember { mutableStateOf<CameraAlert?>(null) }
    LaunchedEffect(cameras) {
        coroutineScope {
            cameras.filter { it.eventsEnabled && !it.eventsUrl.isNullOrBlank() }.forEach { cam ->
                launch(Dispatchers.IO) {
                    CameraRuntime.pollCameraEvents(cam) { alert -> cameraAlertFlow.tryEmit(alert) }
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        cameraAlertFlow.collect { alert ->
            cameraAlert = alert
            delay(3_000)
            if (cameraAlert === alert) cameraAlert = null
        }
    }
    val checkScope = rememberCoroutineScope()
    val chime = rememberSearchChime()
    LaunchedEffect(Unit) {
        chime.play()
        // Same branded globe/orbit opening as VHS-Sat TV, without any LAN search.
        delay(2800)
        introDone = true
    }
    val active = sources.firstOrNull { it.id == selectedId }
    LaunchedEffect(selectedId, tick) {
        val src = active ?: return@LaunchedEffect
        favorites = withContext(Dispatchers.IO) {
            store.favorites(src.id) + store.favorites(GlobusAmbient.FAVORITES_ID)
        }
        hiddenDeadCount = 0
        hiddenSilentCount = 0
        val cached = withContext(Dispatchers.IO) {
            val raw = store.entries(src.id)
            val merged = TimeShift.enrichFromSidecar(src, raw)
            if (merged != raw) store.cacheEntries(src.id, merged)
            merged
        }
        // Cached list is authoritative between explicit refreshes: this keeps
        // verified-health results and hidden dead/adult entries persistent
        // across app restarts without re-fetching hundreds of streams at boot.
        if (cached.isNotEmpty() || src.kind == "file") {
            entries = cached
            error = if (cached.isEmpty()) "Локальный плейлист пуст — удалите источник и загрузите файл снова" else null
            return@LaunchedEffect
        }
        loading = true
        try {
            val fresh = TimeShift.enrichFromSidecar(src, GlobusPlaylist.load(src))
            withContext(Dispatchers.IO) { store.cacheEntries(src.id, fresh) }
            entries = fresh; error = null
        } catch (e: Exception) {
            if (entries.isEmpty()) error = e.message ?: "Не удалось загрузить плейлист"
        } finally { loading = false }
    }
    LaunchedEffect(sources) { if (sources.isEmpty()) showSources = true }
    val selectedAmbient = ambientItems.firstOrNull { it.id == selectedAmbientId }
    fun refreshCustomAmbient() {
        customAmbient = store.customAmbients().filter { java.io.File(it.path).isFile }
    }
    VhsTvTheme {
        Box(Modifier.fillMaxSize()) {
        when {
            !introDone -> GlobusLoading(if (sources.isEmpty()) "Добро пожаловать в Globus-TV…" else "Один плеер — весь мир")
            selectedAmbient != null && selectedAmbient.kind == "clock" -> {
                val pos = ambientItems.indexOfFirst { it.id == selectedAmbient.id }
                fun step(delta: Int) {
                    val next = ambientItems[(pos + delta + ambientItems.size) % ambientItems.size]
                    selectedAmbientId = next.id; lastFocusedChannelId = next.id
                }
                AmbientClockScreen(
                    onBack = { restoreChannelId = lastFocusedChannelId; selectedAmbientId = null },
                    onNext = { step(1) },
                    onPrev = { step(-1) }
                )
            }
            selectedAmbient != null -> {
                val item = selectedAmbient
                val pos = ambientItems.indexOf(item)
                PlayerScreen(
                    channel = ambientChannel(item, pos + 1, store.favoriteKey(GlobusAmbient.uri(item)) in favorites),
                    serverUrl = "", streamUrl = GlobusAmbient.uri(item), loop = true,
                    cameras = cameras,
                    onBack = { restoreChannelId = lastFocusedChannelId; selectedAmbientId = null },
                    onNextChannel = {
                        val next = ambientItems[(pos + 1) % ambientItems.size]
                        selectedAmbientId = next.id; lastFocusedChannelId = next.id
                    },
                    onPrevChannel = {
                        val prev = ambientItems[(pos + ambientItems.size - 1) % ambientItems.size]
                        selectedAmbientId = prev.id; lastFocusedChannelId = prev.id
                    }
                )
            }
            selectedIndex != null && entries.getOrNull(selectedIndex!!) != null && active != null -> {
                val idx = selectedIndex!!
                val e = entries[idx]
                PlayerScreen(
                    channel = channelOf(idx, e, store.favoriteKey(e.url) in favorites), serverUrl = "", streamUrl = e.directUrl ?: e.url,
                    streamHeaders = GlobusHealth.headers(e, active),
                    streamSourceUrl = e.url,
                    archiveEntry = e,
                    cameras = cameras,
                    onBack = { restoreChannelId = lastFocusedChannelId; selectedIndex = null },
                    onNextChannel = {
                        var i = idx + 1; while (i in entries.indices && !adultEnabled && entries[i].adult) i++
                        if (i in entries.indices) { selectedIndex = i; lastFocusedChannelId = i + 1 }
                    },
                    onPrevChannel = {
                        var i = idx - 1; while (i >= 0 && !adultEnabled && entries[i].adult) i--
                        if (i >= 0) { selectedIndex = i; lastFocusedChannelId = i + 1 }
                    }
                )
            }
            showAmbientManager -> {
                GlobusAmbientManagerScreen(
                    store = store,
                    items = customAmbient,
                    onChanged = { refreshCustomAmbient() },
                    onAdded = { id ->
                        refreshCustomAmbient()
                        restoreChannelId = id
                        lastFocusedChannelId = id
                        showAmbientManager = false
                    },
                    onClose = {
                        restoreChannelId = lastFocusedChannelId?.takeIf { id -> ambientItems.any { it.id == id } }
                            ?: ambientItems.firstOrNull()?.id
                        showAmbientManager = false
                    }
                )
            }
            showCameras -> {
                CameraSettingsScreen(
                    cameras = cameras,
                    onCameras = { list -> cameraStore.saveAll(list); cameras = cameraStore.loadAll() },
                    onTestAlert = { cam ->
                        cameraAlertFlow.tryEmit(
                            CameraAlert(cam.id, cam.number, cam.name, "Движение")
                        )
                    },
                    onClose = { showCameras = false }
                )
            }
            showSources || active == null || (entries.isEmpty() && !loading) -> {
                GlobusSourcesScreen(
                    store, sources, selectedId, initialMessage = error,
                    onChanged = {
                        sources = store.sources()
                        adultEnabled = store.adultEnabled()
                        selectedId = store.selectedId()?.takeIf { id -> sources.any { it.id == id } } ?: sources.firstOrNull()?.id
                        tick++
                    },
                    onOpenSource = {
                        sources = store.sources(); adultEnabled = store.adultEnabled(); selectedId = store.selectedId() ?: selectedId
                        tick++; showSources = false
                    },
                    onClose = { sources = store.sources(); adultEnabled = store.adultEnabled(); tick++; showSources = false }
                )
            }
            loading && entries.isEmpty() -> GlobusLoading("Открываем источник…")
            else -> {
                val providerChannels = entries.mapIndexedNotNull { i, e ->
                    if (adultEnabled || !e.adult) channelOf(i, e, store.favoriteKey(e.url) in favorites) else null
                }
                val hiddenAdult = entries.size - providerChannels.size
                val ambientChannels = ambientItems.mapIndexed { index, item ->
                    ambientChannel(item, index + 1, store.favoriteKey(GlobusAmbient.uri(item)) in favorites)
                }
                val channels = providerChannels
                BackHandler { showSources = true }
                Box(Modifier.fillMaxSize()) {
                    ChannelGridScreen(
                        channels = channels,
                        ambientShortcuts = ambientChannels,
                        onAmbientAdd = { showAmbientManager = true },
                        onChannelClick = { ch ->
                            lastFocusedChannelId = ch.id
                            if (ch.sourceType == "ambient") {
                                selectedAmbientId = ch.id; selectedIndex = null
                            } else {
                                selectedAmbientId = null
                                selectedIndex = (ch.id - 1).takeIf { it in entries.indices }
                            }
                        },
                        onReorder = { ids ->
                            val shown = ids.mapNotNull { id -> entries.getOrNull(id - 1) }
                            val hidden = entries.filter { it.adult && !adultEnabled }
                            entries = shown + hidden
                            store.cacheEntries(active!!.id, entries)
                        },
                        standalone = true, headerContext = active?.title.orEmpty() +
                            (if (hiddenDeadCount > 0) "  ·  неисправных скрыто: $hiddenDeadCount" else "") +
                            (if (hiddenSilentCount > 0) "  ·  без звука скрыто: $hiddenSilentCount" else "") +
                            (if (hiddenAdult > 0) "  ·  18+ СКРЫТО: $hiddenAdult" else ""),
                        initialGroup = selectedGroup, onGroupChange = { selectedGroup = it },
                        restoreChannelId = restoreChannelId,
                        onRestoreHandled = { restoreChannelId = null },
                        onChannelFocused = { id -> lastFocusedChannelId = id },
                        previewRequest = { channel ->
                            val source = active
                            val entry = entries.getOrNull(channel.id - 1)
                            val isHttp = entry != null && (
                                entry.url.startsWith("http://", ignoreCase = true) ||
                                    entry.url.startsWith("https://", ignoreCase = true)
                            )
                            if (source != null && channel.sourceType == "iptv" && entry != null && isHttp) {
                                ChannelPreviewRequest(entry.url, GlobusHealth.headers(entry, source))
                            } else null
                        },
                        onSettings = { showSources = true },
                        onCameras = { showCameras = true },
                        onFavoriteToggle = { ch ->
                            val ambient = ch.sourceType == "ambient"
                            val url = if (ambient) ambientItems.firstOrNull { it.id == ch.id }?.let { GlobusAmbient.uri(it) }
                                else entries.getOrNull(ch.id - 1)?.url
                            if (url != null && active != null) {
                                favorites = if (ambient) {
                                    store.toggleFavorite(GlobusAmbient.FAVORITES_ID, url) + store.favorites(active.id)
                                } else {
                                    store.toggleFavorite(active.id, url) + store.favorites(GlobusAmbient.FAVORITES_ID)
                                }
                            }
                        },
                        checking = checking, checkDone = checkedCount, checkTotal = entries.size,
                        onCheck = if (active?.kind == "file") null else ({
                            if (!checking && active != null) {
                                checking = true; checkedCount = 0
                                val sourceAtStart = active
                                checkScope.launch {
                                    try {
                                        val allChecked = GlobusHealth.checkAll(store.entries(active.id).ifEmpty { entries }, active) { n -> checkedCount = n }
                                        val usableEntries = allChecked.filter { it.alive == true && it.hasAudio != false }
                                        val deadCount = allChecked.count { it.alive != true }
                                        val silentCount = allChecked.count { it.alive == true && it.hasAudio == false }
                                        withContext(Dispatchers.IO) { store.cacheEntries(active.id, usableEntries) }
                                        if (selectedId == sourceAtStart.id) {
                                            entries = usableEntries; hiddenDeadCount = deadCount; hiddenSilentCount = silentCount
                                        }
                                    } finally { checking = false }
                                }
                            }
                        })
                    )
                    if (loading) CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.TopEnd).padding(24.dp).size(24.dp),
                        color = VhsColors.Blue, strokeWidth = 2.dp
                    )
                }
            }
        }
        cameraAlert?.let { alert ->
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 22.dp, end = 22.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xF20A1520))
                    .border(1.dp, VhsColors.Teal.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Text(
                    "●  ${alert.message} · камера №${alert.cameraNumber} «${alert.cameraName}»",
                    color = VhsColors.TextPrimary,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1
                )
            }
        }
        }
    }
}

@Composable
private fun GlobusLoading(text: String) {
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(VhsColors.BackgroundDeep, VhsColors.Background, Color(0xFF050D14)))), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            SatelliteSearchAnimation(Modifier.width(440.dp).height(340.dp))
            Text("GLOBUS-TV  ·  ТВОЙ ГЛОБУС", style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.8.sp), color = VhsColors.BlueSoft)
            Spacer(Modifier.height(10.dp))
            Text(text, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp), color = VhsColors.TextPrimary)
            Spacer(Modifier.height(8.dp))
            Text("Твой плейлист · открытые каналы · прямое воспроизведение", style = MaterialTheme.typography.bodyMedium.copy(fontSize = 16.sp), color = VhsColors.TextSecondary)
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun GlobusAmbientManagerScreen(
    store: GlobusStore,
    items: List<GlobusCustomAmbient>,
    onChanged: () -> Unit,
    onAdded: (Int) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var picking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    BackHandler {
        if (picking) { picking = false; message = null } else onClose()
    }

    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(VhsColors.BackgroundDeep, VhsColors.Background, Color(0xFF050D14))))) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 48.dp, vertical = 30.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlobusMark(64)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (picking) "Добавить свой ролик" else "Спокойные сцены",
                        style = MaterialTheme.typography.headlineMedium.copy(fontSize = 38.sp, fontWeight = FontWeight.Bold),
                        color = VhsColors.TextPrimary
                    )
                    Text(
                        if (picking) "Выберите видео на телевизоре или USB‑накопителе"
                        else "Ваши расслабляющие ролики в ленте «Успокоение»",
                        style = MaterialTheme.typography.bodyLarge, color = VhsColors.TextSecondary
                    )
                }
                Button(onClick = {
                    if (picking) { picking = false; message = null } else onClose()
                }) { Text(if (picking) "← К моим роликам" else "← К каналам") }
            }
            Spacer(Modifier.height(18.dp))
            message?.let {
                Text(
                    it, color = VhsColors.Amber, style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(VhsColors.Surface.copy(alpha = .9f))
                        .border(1.dp, VhsColors.Amber.copy(alpha = .32f), RoundedCornerShape(10.dp)).padding(14.dp)
                )
                Spacer(Modifier.height(12.dp))
            }
            if (picking) {
                GlobusLocalPicker(
                    context = context,
                    mode = GlobusLocalPickerMode.VIDEO,
                    onPick = { file ->
                        runCatching { store.addCustomAmbient(file) }
                            .onSuccess { added ->
                                message = null
                                onChanged()
                                onAdded(added.id)
                            }
                            .onFailure { message = "Не удалось добавить ролик: ${it.message ?: "файл недоступен"}" }
                    },
                    onCancel = { picking = false; message = null }
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "Globus‑TV запоминает путь к файлу и не копирует его. Если удалить файл с накопителя, сцена исчезнет из ленты.",
                    color = VhsColors.TextMuted, style = MaterialTheme.typography.bodySmall
                )
            } else {
                Button(onClick = { picking = true; message = null }) { Text("＋ Добавить видео") }
                Spacer(Modifier.height(10.dp))
                Text(
                    "Поддерживаются MP4, MKV, WebM, MOV, TS и другие видеофайлы. Добавленный ролик появляется в ленте «Успокоение» и повторяется по кругу.",
                    color = VhsColors.TextSecondary, style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(18.dp))
                Text(
                    "МОИ РОЛИКИ", color = VhsColors.BlueSoft,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                )
                Spacer(Modifier.height(8.dp))
                if (items.isEmpty()) {
                    Text(
                        "Пока нет своих роликов. Нажмите «＋ Добавить видео» и выберите файл на телевизоре или USB‑накопителе.",
                        color = VhsColors.TextSecondary, style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
                            .background(VhsColors.Surface.copy(alpha = .78f))
                            .border(1.dp, VhsColors.Blue.copy(alpha = .18f), RoundedCornerShape(13.dp)).padding(16.dp)
                    )
                } else {
                    items.forEach { item ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 5.dp).clip(RoundedCornerShape(13.dp))
                                .background(Brush.linearGradient(listOf(VhsColors.SurfaceRaised, VhsColors.Surface)))
                                .border(1.dp, VhsColors.Blue.copy(alpha = .18f), RoundedCornerShape(13.dp)).padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    item.title, color = VhsColors.TextPrimary,
                                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "Личный ролик · ${java.io.File(item.path).name} · зациклено",
                                    color = VhsColors.TextSecondary, style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            Button(onClick = {
                                runCatching { store.removeCustomAmbient(item.id) }
                                    .onSuccess { message = null }
                                    .onFailure { message = "Не удалось удалить ролик: ${it.message ?: "ошибка записи"}" }
                                onChanged()
                            }) { Text("Удалить") }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "Удаляются только добавленные вами ролики; встроенные сцены остаются. Файлы на накопителе при удалении не стираются.",
                    color = VhsColors.TextMuted, style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun GlobusMark(size: Int = 70) {
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape((size * .29f).dp))
            .background(Brush.linearGradient(listOf(VhsColors.Blue, VhsColors.Violet))),
        contentAlignment = Alignment.Center
    ) {
        Text("G", style = MaterialTheme.typography.headlineMedium.copy(fontSize = (size * .52f).sp, fontWeight = FontWeight.Black), color = Color(0xFF06131D))
        Box(Modifier.align(Alignment.BottomEnd).padding(0.dp, 0.dp).size((size * .23f).dp).clip(CircleShape).background(VhsColors.Teal))
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun GlobusSourcesScreen(
    store: GlobusStore, sources: List<GlobusSource>, selectedId: String?, initialMessage: String?,
    onChanged: () -> Unit, onOpenSource: () -> Unit, onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var form by remember { mutableStateOf("") }
    var message by remember(initialMessage) { mutableStateOf(initialMessage) }
    var busy by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var agent by remember { mutableStateOf("") }
    var referer by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var pinNew by remember { mutableStateOf("") }
    var pinNew2 by remember { mutableStateOf("") }
    fun reset() { title = ""; url = ""; user = ""; pass = ""; agent = ""; referer = ""; pin = ""; pinNew = ""; pinNew2 = ""; message = null; busy = false }
    fun saveNew(source: GlobusSource, list: List<GlobusEntry>) {
        runCatching {
            store.upsert(source); store.cacheEntries(source.id, list); store.select(source.id)
        }.onSuccess { message = null; form = ""; reset(); onOpenSource() }
            .onFailure { message = "Не удалось сохранить: ${it.message}"; busy = false }
    }
    fun addUrl() {
        if (busy) return
        if (url.isBlank()) { message = "Вставьте ссылку на M3U/M3U8"; return }
        val source = GlobusSource(title = title.ifBlank { url.substringAfter("://").substringBefore("/").ifBlank { "Мой плейлист" } },
            kind = "url", url = url.trim(), userAgent = agent.trim(), referer = referer.trim())
        busy = true; message = "Загружаю плейлист…"
        scope.launch {
            try { val list = withContext(Dispatchers.IO) { GlobusPlaylist.load(source) }; saveNew(source, list) }
            catch (e: Exception) { message = "Не удалось загрузить: ${e.message}"; busy = false }
        }
    }
    fun addXtream() {
        if (busy) return
        if (url.isBlank() || user.isBlank() || pass.isBlank()) { message = "Заполните адрес, логин и пароль"; return }
        val source = GlobusSource(title = title.ifBlank { "Провайдер · " + url.substringAfter("://").substringBefore("/") },
            kind = "xtream", url = url.trim(), username = user.trim(), encryptedPassword = GlobusSecret.encrypt(pass), password = pass,
            userAgent = agent.trim(), referer = referer.trim())
        busy = true; message = "Входим к провайдеру и получаем плейлист…"
        scope.launch {
            try { val list = withContext(Dispatchers.IO) { GlobusPlaylist.load(source) }; saveNew(source, list) }
            catch (e: Exception) { message = "Провайдер не ответил: ${e.message}"; busy = false }
        }
    }
    fun addPublic(item: GlobusCatalogItem) {
        if (busy) return
        val existing = sources.firstOrNull { it.kind == "public" && it.url == item.url }
        if (existing != null) { store.select(existing.id); onOpenSource(); return }
        val source = GlobusSource(title = item.title, kind = "public", url = item.url)
        busy = true; message = "Загружаю «${item.title}»…"
        scope.launch {
            try { val list = withContext(Dispatchers.IO) { GlobusPlaylist.load(source) }; saveNew(source, list) }
            catch (e: Exception) { message = "Не удалось: ${e.message}"; busy = false }
        }
    }
    fun addIptvPortal() {
        if (busy) return
        if (user.isNotBlank() != pass.isNotBlank()) {
            message = "Укажите и логин, и пароль IPTVPORTAL или оставьте оба поля пустыми"
            return
        }
        busy = true
        message = "Определяю IPTVPORTAL в сети провайдера…"
        scope.launch {
            try {
                val portal = withContext(Dispatchers.IO) {
                    IptvPortalClient.connect(user.trim(), pass)
                }
                val portalTitle = "IPTVPORTAL · " + portal.providerName.ifBlank { "провайдер" }
                val existing = sources.firstOrNull { it.kind == "iptvportal" && it.url == portal.portalBase }
                val source = (existing ?: GlobusSource(
                    title = portalTitle, kind = "iptvportal", url = portal.portalBase
                )).copy(
                    title = portalTitle,
                    url = portal.portalBase,
                    username = user.trim(),
                    encryptedPassword = if (pass.isBlank()) "" else GlobusSecret.encrypt(pass),
                    password = pass,
                    portalMac = portal.mac,
                )
                saveNew(source, portal.entries)
            } catch (e: Exception) {
                message = "IPTVPORTAL: ${e.message ?: "не удалось получить список"}"
                busy = false
            }
        }
    }
    fun refreshSource(src: GlobusSource) {
        if (busy) return
        busy = true; message = "Обновляю «${src.title}»…"
        scope.launch {
            try {
                val list = withContext(Dispatchers.IO) {
                    val parsed = if (src.kind == "iptvportal") {
                        val portal = IptvPortalClient.load(src.url, src.portalMac, src.username, src.password)
                        val title = if (portal.providerName.isBlank()) src.title else
                            "IPTVPORTAL · " + portal.providerName
                        val updated = src.copy(
                            title = title,
                            portalMac = portal.mac.ifBlank { src.portalMac },
                        )
                        if (updated != src) store.upsert(updated)
                        TimeShift.enrichFromSidecar(updated, portal.entries)
                    } else if (src.kind == "file") {
                        GlobusPlaylist.fromFile(java.io.File(src.url)).second
                    } else {
                        TimeShift.enrichFromSidecar(src, GlobusPlaylist.load(src))
                    }
                    parsed
                }
                withContext(Dispatchers.IO) { store.cacheEntries(src.id, list) }
                message = "Обновлено: ${src.title} · ${list.size} каналов"; onChanged()
            } catch (e: Exception) { message = "Ошибка обновления: ${e.message}" } finally { busy = false }
        }
    }
    fun importLocal(file: java.io.File) {
        if (busy) return
        busy = true; message = "Читаю файл плейлиста…"
        scope.launch {
            try {
                val (filename, list) = withContext(Dispatchers.IO) { GlobusPlaylist.fromFile(file) }
                val source = GlobusSource(title = filename, kind = "file", url = file.absolutePath)
                saveNew(source, list)
            } catch (e: Exception) { message = "Не удалось открыть файл: ${e.message}"; busy = false }
        }
    }
    BackHandler(enabled = form.isNotEmpty()) { if (!busy) { form = ""; reset() } }
    BackHandler(enabled = form.isEmpty() && sources.isNotEmpty()) { if (!busy) onClose() }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(VhsColors.BackgroundDeep, VhsColors.Background, Color(0xFF050D14))))) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 48.dp, vertical = 30.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    GlobusLogo(Modifier.height(44.dp).aspectRatio(GLOBUS_LOGO_ASPECT))
                    Spacer(Modifier.height(4.dp))
                    Text("Источники каналов на этом телевизоре", style = MaterialTheme.typography.bodyLarge, color = VhsColors.TextSecondary)
                }
                if (form.isEmpty() && sources.isNotEmpty()) Button(onClick = { if (!busy) onClose() }) { Text("← К каналам") }
            }
            Spacer(Modifier.height(18.dp))
            message?.let {
                Text(it, color = if (busy) VhsColors.BlueSoft else VhsColors.Amber, style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(VhsColors.Surface.copy(alpha = .9f)).border(1.dp, VhsColors.Blue.copy(alpha = .25f), RoundedCornerShape(10.dp)).padding(14.dp))
                Spacer(Modifier.height(12.dp))
            }
            if (busy) LinearProgressLoading()
            when (form) {
                "pin_adult" -> {
                    val turningOn = !store.adultEnabled()
                    GlobusFormTitle(if (turningOn) "Включить взрослые каналы 18+" else "Выключить взрослые каналы 18+", "Введите текущий PIN родительского контроля. По умолчанию — 0000; смените его в настройках.")
                    GlobusInput("PIN-код", pin, password = true) { pin = it.filter(Char::isDigit).take(4) }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                        Button(onClick = {
                            if (!store.checkPin(pin)) { message = "Неверный PIN-код" }
                            else { store.setAdultEnabled(turningOn); reset(); message = if (turningOn) "Взрослые каналы 18+ включены." else "Взрослые каналы 18+ скрыты."; onChanged() }
                        }) { Text(if (turningOn) "Подтвердить и включить" else "Подтвердить и скрыть") }
                        Button(onClick = { form = ""; reset() }) { Text("Отмена") }
                    }
                }
                "pin_change" -> {
                    GlobusFormTitle("Смена PIN-кода родительского контроля", "Текущий PIN по умолчанию — 0000. Новый PIN: ровно 4 цифры. Хранится только хэш.")
                    GlobusInput("Текущий PIN", pin, password = true) { pin = it.filter(Char::isDigit).take(4) }
                    GlobusInput("Новый PIN (4 цифры)", pinNew, password = true) { pinNew = it.filter(Char::isDigit).take(4) }
                    GlobusInput("Повторите новый PIN", pinNew2, password = true) { pinNew2 = it.filter(Char::isDigit).take(4) }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                        Button(onClick = {
                            when {
                                !store.checkPin(pin) -> message = "Текущий PIN указан неверно"
                                !pinNew.matches(Regex("\\d{4}")) -> message = "Новый PIN должен состоять из 4 цифр"
                                pinNew != pinNew2 -> message = "Новые PIN-коды не совпадают"
                                else -> { store.setPin(pinNew); reset(); message = "PIN-код успешно изменён." }
                            }
                        }) { Text("Сохранить новый PIN") }
                        Button(onClick = { form = ""; reset() }) { Text("Отмена") }
                    }
                }
                "url" -> { GlobusFormTitle("Добавить плейлист по ссылке", "Поддерживается M3U/M3U8. Если провайдер выдал персональную ссылку — вставьте её целиком.")
                    GlobusInput("Название (необязательно)", title) { title = it }
                    GlobusInput("Ссылка http://… или https://… ", url) { url = it }
                    GlobusInput("User-Agent (необязательно)", agent) { agent = it }
                    GlobusInput("Referer (необязательно)", referer) { referer = it }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Button(onClick = { addUrl() }, enabled = !busy) { Text("Загрузить и сохранить") }; Button(onClick = { form = ""; reset() }, enabled = !busy) { Text("Отмена") } } }
                "xtream" -> { GlobusFormTitle("Вход Xtream Codes", "Приложение само сформирует адрес get.php?type=m3u_plus и загрузит список каналов провайдера.")
                    GlobusInput("Название (необязательно)", title) { title = it }
                    GlobusInput("Адрес провайдера, например http://host:port", url) { url = it }
                    GlobusInput("Логин", user) { user = it }
                    GlobusInput("Пароль", pass, password = true) { pass = it }
                    GlobusInput("User-Agent (необязательно)", agent) { agent = it }
                    GlobusInput("Referer (необязательно)", referer) { referer = it }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Button(onClick = { addXtream() }, enabled = !busy) { Text("Войти и загрузить") }; Button(onClick = { form = ""; reset() }, enabled = !busy) { Text("Отмена") } } }
                "public" -> { GlobusFormTitle("Поиск открытых плейлистов", "Публичный каталог iptv-org: открытые бесплатные потоки. Некоторые могут быть выключены или недоступны в вашем регионе.")
                    GlobusInput("Поиск: новости, кино, спорт, Россия, русский…", query) { query = it }
                    val found = GlobusCatalog.search(query)
                    if (found.isEmpty()) Text("Ничего не найдено. Попробуйте «новости», «кино», «спорт», «Россия» или «русский».", color = VhsColors.TextSecondary, modifier = Modifier.padding(14.dp))
                    found.forEach { item ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp).clip(RoundedCornerShape(12.dp)).background(VhsColors.Surface.copy(alpha = .86f)).border(1.dp, VhsColors.Blue.copy(alpha = .16f), RoundedCornerShape(12.dp)).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) { Text(item.title, color = VhsColors.TextPrimary, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)); Text(item.subtitle, color = VhsColors.TextMuted, style = MaterialTheme.typography.bodySmall) }
                            Button(onClick = { addPublic(item) }, enabled = !busy) { Text("Добавить") }
                        }
                    }
                    Button(onClick = { form = ""; reset() }, enabled = !busy, modifier = Modifier.padding(top = 10.dp)) { Text("Назад к источникам") } }
                "iptvportal" -> {
                    GlobusFormTitle(
                        "IPTVPORTAL — каналы провайдера",
                        "Провайдер определяется по сети телевизора. Если он подключён к IPTVPORTAL, приложение получит каналы по вашему тарифу. Если авторизация идёт по сети/IP, просто нажмите «Подключить» — логин и пароль не нужны."
                    )
                    GlobusInput("Логин IPTVPORTAL (необязательно)", user) { user = it }
                    GlobusInput("Пароль IPTVPORTAL (необязательно)", pass, password = true) { pass = it }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                        Button(onClick = { addIptvPortal() }, enabled = !busy) { Text("Подключить") }
                        Button(onClick = { form = ""; reset() }, enabled = !busy) { Text("Отмена") }
                    }
                }
                "files" -> GlobusLocalPicker(
                    context = context,
                    onPick = { file -> importLocal(file) },
                    onCancel = { if (!busy) { form = ""; reset() } }
                )
                else -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { form = "url" }, enabled = !busy) { Text("＋ Ссылка M3U") }
                        Button(onClick = { form = "xtream" }, enabled = !busy) { Text("Xtream Codes") }
                        Button(onClick = { form = "files" }, enabled = !busy) { Text("＋ Файл .m3u") }
                        Button(onClick = { form = "public" }, enabled = !busy) { Text("Найти открытый плейлист") }
                        Button(onClick = { form = "iptvportal"; message = null }, enabled = !busy) { Text("IPTVPORTAL") }
                    }
                    Spacer(Modifier.height(16.dp))
                    if (sources.isEmpty()) {
                        Text("Добавьте свой первый источник", color = VhsColors.TextPrimary, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold))
                        Spacer(Modifier.height(6.dp))
                        Text("Свой плейлист провайдера, локальный файл или открытый каталог. Настройки и логины хранятся только на этом ТВ.", color = VhsColors.TextSecondary, style = MaterialTheme.typography.bodyLarge)
                    }
                    sources.forEach { src ->
                        val isSel = src.id == selectedId
                        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp).clip(RoundedCornerShape(13.dp))
                            .background(Brush.linearGradient(listOf(VhsColors.SurfaceRaised, VhsColors.Surface)))
                            .border(if (isSel) 2.dp else 1.dp, if (isSel) VhsColors.Blue else VhsColors.Blue.copy(alpha = .18f), RoundedCornerShape(13.dp)).padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(src.title, color = VhsColors.TextPrimary, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${src.kindLabel}  ·  ${src.detail}" + if (isSel) "  ·  ВЫБРАН" else "", color = if (isSel) VhsColors.BlueSoft else VhsColors.TextSecondary, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { store.select(src.id); onOpenSource() }, enabled = !busy) { Text(if (isSel) "Открыть" else "Смотреть") }
                                Button(onClick = { refreshSource(src) }, enabled = !busy) { Text("Обновить") }
                                Button(onClick = {
                                    val wasSelected = src.id == selectedId
                                    store.remove(src.id); reset()
                                    if (wasSelected) message = "Источник удалён. Выберите или добавьте другой."
                                    onChanged()
                                }, enabled = !busy) { Text("Удалить") }
                            }
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(VhsColors.Surface.copy(alpha = .78f)).border(1.dp, VhsColors.Violet.copy(alpha = .26f), RoundedCornerShape(13.dp)).padding(16.dp)) {
                        Text("РОДИТЕЛЬСКИЙ КОНТРОЛЬ", color = VhsColors.Violet, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp))
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Взрослые каналы 18+", color = VhsColors.TextPrimary, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                                Text(if (store.adultEnabled()) "Включены · PIN подтверждён" else "Скрыты · требуют PIN (по умолчанию 0000)", color = VhsColors.TextSecondary, style = MaterialTheme.typography.bodyMedium)
                            }
                            Button(onClick = { pin = ""; pinNew = ""; pinNew2 = ""; message = null; form = "pin_adult" }, enabled = !busy) { Text(if (store.adultEnabled()) "Выключить 18+" else "Включить 18+") }
                            Spacer(Modifier.width(10.dp))
                            Button(onClick = { pin = ""; pinNew = ""; pinNew2 = ""; message = null; form = "pin_change" }, enabled = !busy) { Text("Сменить PIN") }
                        }
                        Text("Категория определяется по метаданным: group-title и названию канала (18+, XXX, Adult, для взрослых и т.п.). PIN хранится как SHA-256; забытый PIN можно сбросить только очисткой данных приложения.", color = VhsColors.TextMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 7.dp))
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("Пароли Xtream шифруются Android Keystore. Globus-TV не подключается к серверу VHS-Sat-Lite и не обещает искать закрытые платные плейлисты без данных провайдера.", color = VhsColors.TextMuted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable private fun LinearProgressLoading() { CircularProgressIndicator(Modifier.size(22.dp), color = VhsColors.Blue, strokeWidth = 2.dp) }

@Composable private fun GlobusFormTitle(title: String, detail: String) {
    Text(title, color = VhsColors.TextPrimary, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold))
    Text(detail, color = VhsColors.TextSecondary, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
}

@Composable private fun GlobusInput(label: String, value: String, password: Boolean = false, onChange: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, color = VhsColors.TextSecondary, style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(3.dp))
        BasicTextField(value = value, onValueChange = onChange, singleLine = true,
            textStyle = TextStyle(color = VhsColors.TextPrimary, fontSize = 19.sp),
            cursorBrush = SolidColor(VhsColors.Blue),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(9.dp)).background(VhsColors.Surface.copy(alpha = .92f)).border(1.dp, VhsColors.Blue.copy(alpha = .32f), RoundedCornerShape(9.dp)).padding(horizontal = 13.dp, vertical = 11.dp),
            decorationBox = { inner -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) { if (value.isBlank()) Text(" ", color = VhsColors.TextMuted); inner() } })
    }
}
