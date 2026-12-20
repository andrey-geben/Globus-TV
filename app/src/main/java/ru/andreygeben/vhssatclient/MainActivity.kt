package ru.andreygeben.vhssatclient

import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.tv.material3.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import ru.andreygeben.vhssatclient.data.Channel
import ru.andreygeben.vhssatclient.data.ChannelOrderStore
import ru.andreygeben.vhssatclient.data.ServerUrlStore
import ru.andreygeben.vhssatclient.data.applyChannelOrder
import ru.andreygeben.vhssatclient.network.ApiClient
import ru.andreygeben.vhssatclient.network.ServerDiscovery
import ru.andreygeben.vhssatclient.network.normalizeServerUrl
import ru.andreygeben.vhssatclient.ui.ChannelGridScreen
import ru.andreygeben.vhssatclient.ui.GlobusApp
import ru.andreygeben.vhssatclient.ui.PlayerScreen
import ru.andreygeben.vhssatclient.ui.SatelliteSearchAnimation
import ru.andreygeben.vhssatclient.ui.rememberSearchChime
import ru.andreygeben.vhssatclient.ui.VhsColors
import ru.andreygeben.vhssatclient.ui.VhsTvTheme

private const val MIN_STARTUP_INTRO_MS = 3200L

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keepGlobusAwake()
        setContent {
            if (resources.getBoolean(R.bool.is_standalone_tv)) {
                GlobusApp()
            } else {
                VHSApp()
            }
        }
    }

    /**
     * Globus-TV is a TV app: the picture must stay visible for the whole time
     * the activity is on screen. A window-scoped KEEP_SCREEN_ON flag prevents
     * both display timeout and the Android TV dream/screensaver; it stops
     * applying as soon as this window is no longer visible. Session-wide, so
     * it covers the intro, channel grid/tables, settings, HDR/HLS playback,
     * every built-in calm scene and the full-screen clock.
     */
    private fun keepGlobusAwake() {
        if (resources.getBoolean(R.bool.is_standalone_tv)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    override fun onResume() {
        super.onResume()
        // Re-assert after returning from another activity/dialog or from the screensaver.
        keepGlobusAwake()
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun VHSApp() {
    val context = LocalContext.current
    val store = remember { ServerUrlStore(context) }
    val orderStore = remember { ChannelOrderStore(context.applicationContext) }
    val api = remember { ApiClient() }
    val discovery = remember { ServerDiscovery(context.applicationContext) }
    val searchChime = rememberSearchChime()
    val scope = rememberCoroutineScope()
    val introStartedAt = remember { SystemClock.elapsedRealtime() }

    var serverUrl by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var isSearching by remember { mutableStateOf(false) }
    var discoveryError by remember { mutableStateOf<String?>(null) }
    var channels by remember { mutableStateOf<List<Channel>>(emptyList()) }
    var orderedIds by remember { mutableStateOf<List<Int>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var selectedChannel by remember { mutableStateOf<Channel?>(null) }
    var urlInput by remember { mutableStateOf("") }
    var searchGeneration by remember { mutableStateOf(0) }

    // One soft hit per startup/discovery session, not per screen transition and
    // never on rotation/recomposition. The OR key stays true while Loading is
    // replaced by the LAN Search screen.
    LaunchedEffect(isLoading || isSearching, searchGeneration) {
        if (isLoading || isSearching) searchChime.play()
    }

    // Startup: try the saved URL first. If it is not reachable (new installation,
    // server moved to another IP), automatically listen for UDP beacons and
    // connect to the first VHS-Sat-Lite server that answers /api/channels.
    LaunchedEffect(searchGeneration) {
        if (serverUrl != null) return@LaunchedEffect
        error = null

        if (searchGeneration == 0) {
            val saved = try {
                store.serverUrl.first()
            } catch (_: Exception) {
                null
            }
            if (saved != null) {
                urlInput = saved
                try {
                    orderedIds = orderStore.load(saved)
                    channels = applyChannelOrder(api.fetchChannels(saved), orderedIds)
                    // Let the branded globe/orbit intro and its short hit play
                    // through even if the saved server answers instantly.
                    val remaining = MIN_STARTUP_INTRO_MS - (SystemClock.elapsedRealtime() - introStartedAt)
                    if (remaining > 0) delay(remaining)
                    serverUrl = saved
                    isLoading = false
                    return@LaunchedEffect
                } catch (_: Exception) {
                    // Saved address is stale — fall through to LAN discovery.
                }
            }
        }

        isLoading = false
        isSearching = true
        while (serverUrl == null && isSearching) {
            val found = discovery.discoverOnce(4_000)
            discoveryError = discovery.lastError
            if (found != null) {
                try {
                    val raw = api.fetchChannels(found.url)
                    orderedIds = orderStore.load(found.url)
                    channels = applyChannelOrder(raw, orderedIds)
                    error = null
                    val remaining = MIN_STARTUP_INTRO_MS - (SystemClock.elapsedRealtime() - introStartedAt)
                    if (remaining > 0) delay(remaining)
                    store.saveUrl(found.url)
                    urlInput = found.url
                    serverUrl = found.url
                    break
                } catch (_: Exception) {
                    // False/spoofed or already-gone beacon: keep listening.
                }
            } else if (discovery.lastError != null) {
                // Do not spin hot if Android refused the socket; retry gently.
                delay(1_000)
            }
        }
        isSearching = false
    }

    // Keep the channel list fresh. If the server IP changes while the app is
    // running, a failed refresh immediately falls back to LAN discovery.
    LaunchedEffect(serverUrl) {
        val currentUrl = serverUrl ?: return@LaunchedEffect
        while (true) {
            // Reflect on-demand idle stops promptly (LIVE -> ПО ЗАПРОСУ).
            delay(15_000)
            if (serverUrl != currentUrl) return@LaunchedEffect
            try {
                channels = applyChannelOrder(api.fetchChannels(currentUrl), orderedIds)
                error = null
            } catch (_: Exception) {
                if (serverUrl != currentUrl) return@LaunchedEffect
                val found = discovery.discoverOnce(4_000)
                if (found != null) {
                    try {
                        val fresh = api.fetchChannels(found.url)
                        if (found.url != currentUrl) {
                            orderedIds = orderStore.load(found.url)
                        }
                        channels = applyChannelOrder(fresh, orderedIds)
                        error = null
                        if (found.url != currentUrl) {
                            store.saveUrl(found.url)
                            urlInput = found.url
                            serverUrl = found.url
                            return@LaunchedEffect
                        }
                    } catch (_: Exception) {
                        // Still unavailable; keep the current state for now.
                    }
                }
                if (channels.isEmpty()) {
                    error = "Не удалось подключиться к серверу"
                }
            }
        }
    }

    VhsTvTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0F0F1A))
        ) {
            when {
                isLoading -> LoadingScreen()

                selectedChannel != null && serverUrl != null -> {
                    val ch = selectedChannel!!
                    PlayerScreen(
                        channel = ch,
                        serverUrl = serverUrl!!,
                        onBack = { selectedChannel = null },
                        onNextChannel = {
                            val idx = channels.indexOfFirst { it.id == ch.id }
                            if (idx in 0 until channels.lastIndex) selectedChannel = channels[idx + 1]
                        },
                        onPrevChannel = {
                            val idx = channels.indexOfFirst { it.id == ch.id }
                            if (idx > 0) selectedChannel = channels[idx - 1]
                        }
                    )
                }

                error != null && serverUrl != null -> ErrorScreen(
                    message = error!!,
                    onRetry = {
                        error = null
                        channels = emptyList()
                        orderedIds = emptyList()
                        selectedChannel = null
                        serverUrl = null
                        isSearching = true
                        searchGeneration++
                    },
                    onChangeServer = {
                        scope.launch {
                            store.clear()
                            error = null
                            channels = emptyList()
                            orderedIds = emptyList()
                            selectedChannel = null
                            serverUrl = null
                            isSearching = false
                            urlInput = ""
                        }
                    }
                )

                serverUrl != null -> {
                    ChannelGridScreen(
                        channels = channels,
                        serverUrl = serverUrl!!,
                        onChannelClick = { channel ->
                            if (channel.running || channel.onDemand) selectedChannel = channel
                        },
                        onReorder = { newOrder ->
                            val currentUrl = serverUrl
                            if (currentUrl != null) {
                                orderedIds = newOrder
                                channels = applyChannelOrder(channels, newOrder)
                                scope.launch {
                                    runCatching { orderStore.save(currentUrl, newOrder) }
                                }
                            }
                        }
                    )
                }

                isSearching -> SearchScreen(
                    detail = discoveryError,
                    onManual = {
                        isSearching = false
                        error = null
                    }
                )

                else -> SetupScreen(
                    urlInput = urlInput,
                    onUrlChange = {
                        urlInput = it
                        error = null
                    },
                    onContinue = {
                        if (isLoading) return@SetupScreen
                        isLoading = true
                        error = null
                        scope.launch {
                            val normalized = normalizeServerUrl(urlInput)
                            if (normalized == null) {
                                error = "Некорректный адрес. Пример: http://192.168.1.10:8301"
                                isLoading = false
                                return@launch
                            }
                            try {
                                val raw = api.fetchChannels(normalized)
                                orderedIds = orderStore.load(normalized)
                                channels = applyChannelOrder(raw, orderedIds)
                                store.saveUrl(normalized)
                                urlInput = normalized
                                serverUrl = normalized
                                error = null
                            } catch (_: Exception) {
                                error = "Сервер недоступен по этому адресу"
                            } finally {
                                isLoading = false
                            }
                        }
                    },
                    onSearchAgain = {
                        error = null
                        isSearching = true
                        searchGeneration++
                    },
                    error = error
                )
            }
        }
    }
}

@Composable
fun LoadingScreen() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(VhsColors.BackgroundDeep, VhsColors.Background, Color(0xFF050D14))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            SatelliteSearchAnimation(
                modifier = Modifier
                    .width(440.dp)
                    .height(340.dp)
            )
            Text(
                text = "VHS-SAT  ·  ДОМАШНЕЕ ТЕЛЕВИДЕНИЕ",
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.8.sp
                ),
                color = VhsColors.BlueSoft
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Подключаемся к серверу…",
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp
                ),
                color = VhsColors.TextPrimary
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Проверяем сохранённый адрес в локальной сети",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 16.sp),
                color = VhsColors.TextSecondary
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SearchScreen(detail: String?, onManual: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(VhsColors.BackgroundDeep, VhsColors.Background, Color(0xFF050D14))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(0.86f),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            SatelliteSearchAnimation(
                modifier = Modifier
                    .width(440.dp)
                    .height(340.dp)
            )
            Text(
                text = "СКАНИРОВАНИЕ ЛОКАЛЬНОЙ СЕТИ",
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.8.sp
                ),
                color = VhsColors.BlueSoft
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Поиск сервера в локальной сети…",
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp
                ),
                color = VhsColors.TextPrimary,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(7.dp))
            Text(
                "VHS-Sat-Lite должен быть запущен в той же сети",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 16.sp),
                color = VhsColors.TextSecondary,
                textAlign = TextAlign.Center
            )
            if (detail != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Диагностика: $detail",
                    style = MaterialTheme.typography.bodySmall,
                    color = VhsColors.Amber,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(Modifier.height(16.dp))
            Button(onClick = onManual) { Text("Ввести адрес вручную") }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SetupScreen(
    urlInput: String,
    onUrlChange: (String) -> Unit,
    onContinue: () -> Unit,
    onSearchAgain: () -> Unit,
    error: String?
) {
    var editing by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(urlInput) }

    BackHandler(enabled = editing) {
        onUrlChange(text)
        editing = false
    }

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF0F0F1A)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(0.8f),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                "VHS-Sat",
                style = MaterialTheme.typography.displaySmall,
                color = Color(0xFFE94560)
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Введите адрес сервера вручную",
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White
            )
            Spacer(Modifier.height(24.dp))

            if (editing) {
                // Нативный EditText через AndroidView — гарантированно принимает ввод
                AndroidView(
                    factory = { ctx ->
                        android.widget.EditText(ctx).apply {
                            setText(text)
                            hint = "http://192.168.1.10:8301"
                            setSingleLine()
                            setTextColor(android.graphics.Color.WHITE)
                            setHintTextColor(android.graphics.Color.GRAY)
                            textSize = 18f
                            setBackgroundColor(android.graphics.Color.parseColor("#1A1A2E"))
                            setPadding(32, 32, 32, 32)
                            addTextChangedListener(object : android.text.TextWatcher {
                                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {
                                    text = s?.toString() ?: ""
                                }
                                override fun afterTextChanged(s: android.text.Editable?) {}
                            })
                            post {
                                requestFocus()
                                val imm = ctx.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                                        as android.view.inputmethod.InputMethodManager
                                imm.showSoftInput(this, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                            }
                        }
                    },
                    update = { et ->
                        if (et.text.toString() != text) {
                            et.setText(text)
                            et.setSelection(text.length)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Button(onClick = {
                        onUrlChange(text)
                        editing = false
                    }) { Text("Готово") }
                    Button(onClick = {
                        editing = false
                    }) { Text("Отмена") }
                }
            } else {
                Button(onClick = { editing = true }) {
                    Text(if (urlInput.isEmpty()) "Ввести адрес" else urlInput)
                }
                Spacer(Modifier.height(16.dp))
                Button(onClick = onContinue) {
                    Text("Продолжить")
                }
            }

            if (error != null) {
                Spacer(Modifier.height(16.dp))
                Text(error, color = Color(0xFFFF6B6B), textAlign = TextAlign.Center)
            }

            Spacer(Modifier.height(16.dp))
            Button(onClick = onSearchAgain) {
                Text("Найти автоматически")
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun ErrorScreen(
    message: String,
    onRetry: () -> Unit,
    onChangeServer: () -> Unit
) {
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF0F0F1A)),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(message, style = MaterialTheme.typography.headlineSmall, color = Color.White)
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Button(onClick = onRetry) { Text("Повторить поиск") }
                Button(onClick = onChangeServer) { Text("Ввести адрес вручную") }
            }
        }
    }
}
