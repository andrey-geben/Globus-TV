package ru.andreygeben.vhssatclient.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed as lazyItemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.tv.material3.*
import coil.compose.AsyncImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ru.andreygeben.vhssatclient.data.Channel
import ru.andreygeben.vhssatclient.globus.GlobusAmbient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class ChannelGroup(
    val id: String,
    val title: String,
    val subtitle: String,
    val accent: Color,
    val channels: List<Channel>,
)

private data class GroupTab(val id: String, val label: String, val count: Int)

private const val LONG_PRESS_REORDER_MS = 250L

private fun groupIdFor(sourceType: String): String = when (sourceType) {
    "ambient" -> "ambient"
    "folder" -> "local"
    "camera", "mosaic" -> "cameras"
    else -> "tv"
}

/** Move one channel inside its own group, leaving other groups' slots intact. */
private fun moveWithinGroup(
    all: List<Channel>, groupId: String, channelId: Int, delta: Int
): List<Channel> {
    val members = all.filter { groupIdFor(it.sourceType) == groupId }.toMutableList()
    val from = members.indexOfFirst { it.id == channelId }
    if (from < 0 || members.size < 2) return all
    val target = (from + delta).coerceIn(0, members.lastIndex)
    if (target == from) return all
    val moved = members.removeAt(from)
    members.add(target, moved)
    val iterator = members.iterator()
    return all.map { channel ->
        if (groupIdFor(channel.sourceType) == groupId) iterator.next() else channel
    }
}

@Composable
fun ChannelGridScreen(
    channels: List<Channel>,
    ambientShortcuts: List<Channel> = emptyList(),
    onAmbientAdd: (() -> Unit)? = null,
    onChannelClick: (Channel) -> Unit,
    onReorder: (List<Int>) -> Unit,
    serverUrl: String = "",
    standalone: Boolean = false,
    headerContext: String = "",
    onSettings: (() -> Unit)? = null,
    checking: Boolean = false,
    checkDone: Int = 0,
    checkTotal: Int = 0,
    onCheck: (() -> Unit)? = null,
    onFavoriteToggle: ((Channel) -> Unit)? = null,
    initialGroup: String = "all",
    onGroupChange: (String) -> Unit = {},
    tableView: Boolean = false,
    onViewChange: ((Boolean) -> Unit)? = null,
    restoreChannelId: Int? = null,
    onRestoreHandled: () -> Unit = {},
    onChannelFocused: ((Int) -> Unit)? = null,
    onCameras: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val firstCardFocus = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()
    val focusRequesters = remember { mutableMapOf<Int, FocusRequester>() }
    val tabFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    var selectedGroup by remember { mutableStateOf(if (initialGroup == "ambient") "all" else initialGroup) }
    var focusedTabId by remember { mutableStateOf<String?>(null) }
    var focusedChannelId by remember { mutableStateOf<Int?>(null) }
    var cardHasFocus by remember { mutableStateOf(false) }
    var reorderId by remember { mutableStateOf<Int?>(null) }
    var reorderGroupId by remember { mutableStateOf<String?>(null) }
    // Swallow the holding OK's repeats/KeyUp (and the confirming OK's tail)
    // so entering or committing reorder cannot be triggered by the same press.
    var reorderKeyLocked by remember { mutableStateOf(false) }
    var workingChannels by remember { mutableStateOf(channels) }
    // A D-pad click on a tab may move focus into the new grid immediately.
    // Ignore that same event's tail so choosing a group never launches a channel.
    var suppressCardClicksUntil by remember { mutableStateOf(0L) }

    // While moving, the grid shows the local draft. Server list refreshes keep
    // updating the parent; they are applied to the draft only after OK/Cancel.
    LaunchedEffect(channels, reorderId) {
        if (reorderId == null) workingChannels = channels
    }
    val displayChannels = if (reorderId != null) workingChannels else channels
    val liveCount = displayChannels.count { it.running }

    // TV is the main group; media folders are local channels; cameras and
    // camera mosaics live in a separate camera group. Unknown types stay in TV.
    val tvChannels = displayChannels.filter { groupIdFor(it.sourceType) == "tv" }
    val favoriteChannels = displayChannels.filter { it.favorite }
    val localChannels = displayChannels.filter { groupIdFor(it.sourceType) == "local" }
    val cameraChannels = displayChannels.filter { groupIdFor(it.sourceType) == "cameras" }
    // Genre is programme metadata from the provider's M3U group-title. The
    // same channels are sliced into tabs; no extra stream or playlist is made.
    fun genreOf(channel: Channel): String = channel.genre.trim().ifEmpty { channel.groupTitle.orEmpty().trim() }
    fun genreLabel(raw: String): String = when (raw) {
        "Информационные" -> "Новости"
        "Спортивные" -> "Спорт"
        "Музыкальные" -> "Музыка"
        else -> raw
    }
    val genreOrder = listOf(
        "Эфирные", "Информационные", "Документальные", "Детские", "Кино",
        "Спортивные", "Музыкальные", "Познавательные", "Развлекательные",
        "Региональные", "Инфоканалы", "Увлечения", "ТуганТЕЛ", "Телемагазины"
    )
    val genresPresent = displayChannels.filter { it.sourceType != "ambient" }.map(::genreOf).filter { it.isNotBlank() }.toSet()
    val genreNames = genreOrder.filter { it in genresPresent } + genresPresent.filter { it !in genreOrder }.sorted()
    val groups = listOfNotNull(
        ChannelGroup(
            "tv", "Телевидение", "IPTV и эфирные каналы", VhsColors.Blue, tvChannels
        ).takeIf { tvChannels.isNotEmpty() },
        ChannelGroup(
            "local", "Локальные каналы", "Видео из папок сервера", VhsColors.Violet, localChannels
        ).takeIf { localChannels.isNotEmpty() },
        ChannelGroup(
            "cameras", "Камеры", "Онлайн-камеры и мозаики", VhsColors.Teal, cameraChannels
        ).takeIf { cameraChannels.isNotEmpty() },
    )
    val favoriteGroup = if (standalone && favoriteChannels.isNotEmpty())
        ChannelGroup("favorites", "★ Избранное", "Каналы, отмеченные звёздочкой", VhsColors.Amber, favoriteChannels)
    else null
    val tabs = if (standalone) listOfNotNull(
        GroupTab("all", "Все", displayChannels.size),
        GroupTab("favorites", "★ Избранное", favoriteChannels.size),
    ) + genreNames.map { GroupTab("genre:$it", genreLabel(it), tvChannels.count { c -> genreOf(c) == it }) } + listOf(
        GroupTab("tv", "Каналы", tvChannels.size),
    ) else listOf(
        GroupTab("all", "Все", displayChannels.size),
    ) + genreNames.map { GroupTab("genre:$it", genreLabel(it), tvChannels.count { c -> genreOf(c) == it }) } + listOf(
        GroupTab("tv", "ТВ", tvChannels.size),
        GroupTab("local", "Локальные", localChannels.size),
        GroupTab("cameras", "Камеры", cameraChannels.size),
    )
    val visibleGroups = when (selectedGroup) {
        "all" -> groups
        "favorites" -> listOfNotNull(favoriteGroup)
        else -> if (selectedGroup.startsWith("genre:")) {
            val genre = selectedGroup.removePrefix("genre:")
            val members = tvChannels.filter { genreOf(it) == genre }
            val accent = VhsColors.ChannelAccents[genreNames.indexOf(genre).coerceAtLeast(0) % VhsColors.ChannelAccents.size]
            listOf(ChannelGroup(selectedGroup, genreLabel(genre), "Жанр канала", accent, members)).filter { it.channels.isNotEmpty() }
        } else groups.filter { it.id == selectedGroup }
    }
    val selectedTab = tabs.firstOrNull { it.id == selectedGroup } ?: tabs.first()
    val firstAmbientFocus = remember { FocusRequester() }
    val favoriteTarget = displayChannels.firstOrNull { it.id == focusedChannelId }

    fun moveSelected(delta: Int) {
        val id = reorderId ?: return
        val groupId = reorderGroupId ?: return
        val moved = moveWithinGroup(workingChannels, groupId, id, delta)
        if (moved !== workingChannels) workingChannels = moved
    }

    fun commitReorder() {
        if (reorderId == null) return
        val newOrder = workingChannels.map { it.id }
        reorderId = null
        reorderGroupId = null
        onReorder(newOrder)
    }

    fun cancelReorder() {
        if (reorderId == null) return
        reorderId = null
        reorderGroupId = null
    }

    fun jumpToGenreTabs() {
        if (reorderId != null) return
        val targetId = (tabs.firstOrNull { it.id == selectedGroup } ?: tabs.firstOrNull())?.id ?: return
        val requester = tabFocusRequesters.getOrPut(targetId) { FocusRequester() }
        runCatching { requester.requestFocus() }
    }

    BackHandler(enabled = reorderId != null) { cancelReorder() }

    // On return from the player restore the exact card and scroll position,
    // instead of jumping back to the first channel. On normal entry use first.
    LaunchedEffect(selectedGroup, channels.isNotEmpty(), tableView) {
        focusedChannelId = null
        cardHasFocus = false
        if (restoreChannelId != null && ambientShortcuts.any { it.id == restoreChannelId }) {
            // The calm scenes live in the persistent top strip; restore their own button focus.
            delay(100)
            runCatching { (focusRequesters[restoreChannelId!!] ?: firstAmbientFocus).requestFocus() }
            onRestoreHandled()
        } else if (channels.isNotEmpty()) {
            delay(60)
            val targetId = restoreChannelId
            val ordered = visibleGroups.flatMap { it.channels }
            val target = targetId?.let { wanted -> ordered.firstOrNull { it.id == wanted }?.id }
            if (tableView) {
                val targetIndex = ordered.indexOfFirst { it.id == target }
                runCatching { listState.scrollToItem(targetIndex.coerceAtLeast(0)) }
            } else {
                var lazyIndex = 0
                var targetLazy = -1
                visibleGroups.forEach { group ->
                    if (target != null && group.channels.any { it.id == target }) targetLazy = lazyIndex + 1 + group.channels.indexOfFirst { it.id == target }
                    lazyIndex += 1 + group.channels.size
                }
                runCatching { gridState.scrollToItem(targetLazy.coerceAtLeast(0)) }
            }
            delay(180)
            val requester = if (target != null) focusRequesters[target] else null
            runCatching { (requester ?: firstCardFocus).requestFocus() }
            if (restoreChannelId != null) onRestoreHandled()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF07131D), VhsColors.Background, Color(0xFF050D14))
                )
            )
            .onPreviewKeyEvent { event ->
                val isOkKey = event.key == Key.DirectionCenter || event.key == Key.Enter
                if (isOkKey && reorderKeyLocked) {
                    if (event.type == KeyEventType.KeyUp) reorderKeyLocked = false
                    return@onPreviewKeyEvent true
                }
                if (reorderId == null) {
                    if ((event.key == Key.Menu || event.key == Key.Info) && onFavoriteToggle != null &&
                        focusedTabId == null && cardHasFocus && focusedChannelId != null
                    ) {
                        val focusedChannel = displayChannels.firstOrNull { it.id == focusedChannelId }
                        if (event.type == KeyEventType.KeyDown && focusedChannel != null) {
                            onFavoriteToggle(focusedChannel)
                        }
                        return@onPreviewKeyEvent true
                    }
                    return@onPreviewKeyEvent false
                }
                val keyDown = event.type == KeyEventType.KeyDown
                when (event.key) {
                    Key.DirectionLeft -> { if (keyDown) moveSelected(-1); true }
                    Key.DirectionRight -> { if (keyDown) moveSelected(1); true }
                    Key.DirectionUp -> { if (keyDown) moveSelected(-5); true }
                    Key.DirectionDown -> { if (keyDown) moveSelected(5); true }
                    Key.DirectionCenter, Key.Enter -> {
                        if (keyDown) {
                            reorderKeyLocked = true
                            commitReorder()
                        }
                        true
                    }
                    Key.Back -> {
                        if (keyDown) cancelReorder()
                        true
                    }
                    else -> false
                }
            }
    ) {
        // Soft blue/violet glows give depth without competing with the cards.
        Canvas(modifier = Modifier.matchParentSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x3338BDF8), Color(0x0038BDF8)),
                    center = Offset(size.width * 0.82f, size.height * 0.02f),
                    radius = size.width * 0.42f
                ),
                radius = size.width * 0.42f,
                center = Offset(size.width * 0.82f, size.height * 0.02f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x2A818CF8), Color(0x00818CF8)),
                    center = Offset(size.width * 0.10f, size.height * 0.98f),
                    radius = size.width * 0.38f
                ),
                radius = size.width * 0.38f,
                center = Offset(size.width * 0.10f, size.height * 0.98f)
            )
        }
        BackdropWireGlobe(Modifier.matchParentSize())

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 42.dp, end = 42.dp, top = 24.dp, bottom = 14.dp)
        ) {
            GridHeader(total = channels.size, live = liveCount, standalone = standalone,
                contextLabel = headerContext, onSettings = onSettings, onCameras = onCameras, checking = checking,
                checkDone = checkDone, checkTotal = checkTotal, onCheck = onCheck,
                tableView = tableView, onViewChange = onViewChange)
            Spacer(Modifier.height(13.dp))
            // Persistent calm-scene border between the app header/tabs and the TV list.
            // It is never a tab, channel card, table row, favorite or health-check item.
            if (standalone && (ambientShortcuts.isNotEmpty() || onAmbientAdd != null)) {
                AmbientShortcutStrip(
                    modifier = Modifier.fillMaxWidth(),
                    items = ambientShortcuts, focusRequesters = focusRequesters,
                    firstFocus = firstAmbientFocus,
                    onAdd = onAmbientAdd,
                    onOpen = { channel -> onChannelClick(channel) },
                    onFocused = { channel ->
                        focusedChannelId = channel.id
                        onChannelFocused?.invoke(channel.id)
                    }
                )
                // The two colour ribbons are a close pair with independent scroll.
                Spacer(Modifier.height(4.dp))
            }

            // Category/filter ribbon sits BELOW the calming ambient-scene border.
            // The full genre list scrolls horizontally and follows D-pad focus.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    GroupTabs(
                        tabs = tabs, selectedId = selectedGroup,
                        showGroupsLabel = !standalone,
                        focusRequesters = tabFocusRequesters,
                        onFocusState = { tabId, isFocused ->
                            if (isFocused) focusedTabId = tabId
                            else if (focusedTabId == tabId) focusedTabId = null
                        },
                        onSelect = {
                            if (reorderId == null) {
                                selectedGroup = it
                                onGroupChange(it)
                                suppressCardClicksUntil = SystemClock.uptimeMillis() + 450L
                            }
                        }
                    )
                }
            }
            Spacer(Modifier.height(10.dp))

            if (channels.isEmpty()) {
                EmptyGridState(Modifier.fillMaxWidth().weight(1f),
                    detail = if (standalone) "Откройте «Источники» и добавьте плейлист" else "Проверьте сервер в приложении или на вкладке «Каналы»")
            } else if (visibleGroups.isEmpty()) {
                EmptyGridState(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    title = "${selectedTab.label}: пока пусто",
                    detail = when (selectedGroup) {
                        "favorites" -> "Встаньте на канал и нажмите MENU или INFO — ★ добавит его сюда"
                        "local" -> "Каналы из папок сервера появятся здесь автоматически"
                        "cameras" -> "Камеры и мозаики появятся здесь автоматически"
                        else -> "В этой группе пока нет каналов"
                    }
                )
            } else if (tableView && standalone) {
                GlobusChannelTable(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    groups = visibleGroups, listState = listState,
                    focusRequesters = focusRequesters,
                    onChannelClick = { channel ->
                        if (focusedTabId == null) onChannelClick(channel)
                    },
                    onFocus = { channel, isFocused ->
                        if (isFocused) {
                            focusedChannelId = channel.id
                            cardHasFocus = true
                            onChannelFocused?.invoke(channel.id)
                        } else cardHasFocus = false
                    }
                )
            } else {
                LazyVerticalGrid(
                    // Six narrower cards per row keep three complete rows visible above the footer.
                    columns = GridCells.Fixed(6),
                    state = gridState,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(bottom = 10.dp, top = 0.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    visibleGroups.forEachIndexed { groupIndex, group ->
                        item(key = "header-${group.id}", span = { GridItemSpan(maxLineSpan) }) {
                            ChannelSectionHeader(group)
                        }
                        itemsIndexed(group.channels, key = { _, channel -> channel.id }) { index, channel ->
                            val isMoving = reorderId == channel.id
                            ChannelCard(
                                channel = channel,
                                logoUrl = channel.logoUrl?.let { url ->
                                    if (url.startsWith("http://") || url.startsWith("https://")) url
                                    else serverUrl.trimEnd('/') + "/" + url.trimStart('/')
                                },
                                onClick = {
                                    if (reorderId == null && focusedTabId == null &&
                                        SystemClock.uptimeMillis() >= suppressCardClicksUntil
                                    ) {
                                        onChannelClick(channel)
                                    }
                                },
                                onLongPress = {
                if (reorderId == null && selectedGroup != "favorites" && !selectedGroup.startsWith("genre:") && channel.sourceType != "ambient" && focusedTabId == null &&
                                        SystemClock.uptimeMillis() >= suppressCardClicksUntil
                                    ) {
                                        workingChannels = channels
                                        reorderGroupId = groupIdFor(channel.sourceType)
                                        reorderKeyLocked = true
                                        reorderId = channel.id
                                    }
                                },
                                reorderMode = reorderId != null,
                                isMoving = isMoving,
                                onFocusChange = { isFocused ->
                                    if (isFocused) {
                                        focusedChannelId = channel.id
                                        cardHasFocus = true
                                        onChannelFocused?.invoke(channel.id)
                                    }
                                    else cardHasFocus = false
                                },
                                onLeftAtEdge = if (index % 6 == 0) {
                                    { jumpToGenreTabs() }
                                } else null,
                                focusRequester = focusRequesters.getOrPut(channel.id) {
                                    if (groupIndex == 0 && index == 0) firstCardFocus else FocusRequester()
                                }
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            GridFooter(
                liveCount = liveCount,
                standalone = standalone,
                totalCount = channels.size,
                canReorder = !tableView && selectedGroup != "favorites" && !selectedGroup.startsWith("genre:"),
                reorderName = reorderId?.let { id ->
                    workingChannels.firstOrNull { it.id == id }?.name
                }
            )
        }
    }
}

@Composable
private fun AmbientShortcutStrip(
    modifier: Modifier,
    items: List<Channel>,
    focusRequesters: MutableMap<Int, FocusRequester>,
    firstFocus: FocusRequester,
    onAdd: (() -> Unit)?,
    onOpen: (Channel) -> Unit,
    onFocused: (Channel) -> Unit
) {
    BoxWithConstraints(modifier) {
        val stripScroll = rememberScrollState()
        val tileWidth = ((maxWidth - 18.dp) / 7).coerceAtLeast(112.dp)
        val addFocus = remember { FocusRequester() }
        // Deliberately NOT a mosaic/table and NOT channel cards: a compact strip
        // of equal colour-coded launch buttons, like a decorative trim between
        // the app header and TV list — outside provider sorting/counts/checks.
        Row(
            Modifier.fillMaxWidth().horizontalScroll(stripScroll),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEachIndexed { index, channel ->
                AmbientShortcutButton(
                    channel = channel,
                    modifier = Modifier.width(tileWidth),
                    focusRequester = focusRequesters.getOrPut(channel.id) {
                        if (index == 0) firstFocus else FocusRequester()
                    },
                    onOpen = { onOpen(channel) },
                    onFocused = { onFocused(channel) }
                )
            }
            if (onAdd != null) {
                AmbientAddButton(
                    modifier = Modifier.width(tileWidth),
                    focusRequester = if (items.isEmpty()) firstFocus else addFocus,
                    onOpen = onAdd
                )
            }
        }
    }
}

private data class AmbientLook(val start: Color, val end: Color, val ink: Color)

/**
 * Quiet astronomical backdrop: a large orthographic wire globe, two thirds visible,
 * its north pole tilted ~23.4° toward the viewer and the axis rolled diagonally.
 * No fills, continents or bright rim — only slightly lighter meridians/parallels.
 */
@Composable
private fun BackdropWireGlobe(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val radius = h * .64f
        // Right limb at 2/3 of the diameter ⇒ left third is outside the screen.
        val cx = radius * .34f
        val cy = h * .55f
        val tilt = Math.toRadians(23.4)
        val roll = Math.toRadians(-17.0)
        val ct = kotlin.math.cos(tilt).toFloat()
        val st = kotlin.math.sin(tilt).toFloat()
        val cr = kotlin.math.cos(roll).toFloat()
        val sr = kotlin.math.sin(roll).toFloat()

        fun point(latDeg: Double, lonDeg: Double): Triple<Float, Float, Float> {
            val lat = Math.toRadians(latDeg)
            val lon = Math.toRadians(lonDeg)
            val x = kotlin.math.cos(lat) * kotlin.math.sin(lon)
            val y = kotlin.math.sin(lat)
            val z = kotlin.math.cos(lat) * kotlin.math.cos(lon)
            // Tilt north pole toward the viewer, then roll the apparent axis in-plane.
            val y1 = y * ct - z * st
            val z1 = y * st + z * ct
            val x2 = x * cr - y1 * sr
            val y2 = x * sr + y1 * cr
            return Triple((cx + radius * x2).toFloat(), (cy - radius * y2).toFloat(), z1.toFloat())
        }

        fun frontSegment(a: Triple<Float, Float, Float>, b: Triple<Float, Float, Float>, color: Color, stroke: Float) {
            if (a.third >= 0f && b.third >= 0f) {
                drawLine(color, Offset(a.first, a.second), Offset(b.first, b.second), strokeWidth = stroke, cap = StrokeCap.Round)
            }
        }

        val ink = Color(0xFF7CA8BD)
        val stroke = 1.15.dp.toPx()
        // Parallels follow the tilted axis; the equator is a touch more present.
        for (lat in -75..75 step 15) {
            val color = ink.copy(alpha = if (lat == 0) .30f else .175f)
            var prev = point(lat.toDouble(), -180.0)
            var lon = -176.0
            while (lon <= 180.0) {
                val next = point(lat.toDouble(), lon)
                frontSegment(prev, next, color, if (lat == 0) stroke * 1.22f else stroke)
                prev = next
                lon += 4.0
            }
        }
        // Meridians every 15° converge at the tilted north pole.
        for (lon in -180..165 step 15) {
            val color = ink.copy(alpha = if (lon == 0) .25f else .17f)
            var prev = point(-90.0, lon.toDouble())
            var lat = -86.0
            while (lat <= 90.0) {
                val next = point(lat, lon.toDouble())
                frontSegment(prev, next, color, stroke)
                prev = next
                lat += 4.0
            }
        }
        drawCircle(
            color = ink.copy(alpha = .22f), radius = radius, center = Offset(cx, cy),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke * 1.35f)
        )
    }
}

/** Fourteen genre identities, drawn from the same jewel-toned family as the ambient strip. */
private fun genreLook(tabId: String): AmbientLook? {
    if (!tabId.startsWith("genre:")) return when (tabId) {
        "all" -> AmbientLook(Color(0xFF38BDF8), Color(0xFF0369A1), Color(0xFFF4FBFF))
        "favorites" -> AmbientLook(Color(0xFFFBBF24), Color(0xFFEA580C), Color(0xFF1D1002))
        "tv" -> AmbientLook(Color(0xFF60A5FA), Color(0xFF1D4ED8), Color.White)
        "local" -> AmbientLook(Color(0xFFA78BFA), Color(0xFF6D28D9), Color.White)
        "cameras" -> AmbientLook(Color(0xFF2DD4BF), Color(0xFF0F766E), Color(0xFF031A17))
        else -> null
    }
    return when (tabId.removePrefix("genre:")) {
        "Эфирные" -> AmbientLook(Color(0xFF38BDF8), Color(0xFF0369A1), Color(0xFFF4FBFF))
        "Информационные" -> AmbientLook(Color(0xFFFB7185), Color(0xFFBE123C), Color.White)
        "Документальные" -> AmbientLook(Color(0xFF818CF8), Color(0xFF4338CA), Color.White)
        "Детские" -> AmbientLook(Color(0xFFFBBF5A), Color(0xFFEA580C), Color(0xFF261303))
        "Кино" -> AmbientLook(Color(0xFFF472B6), Color(0xFF9D174D), Color.White)
        "Спортивные" -> AmbientLook(Color(0xFF34D399), Color(0xFF047857), Color(0xFF041A12))
        "Музыкальные" -> AmbientLook(Color(0xFFA78BFA), Color(0xFF6D28D9), Color.White)
        "Познавательные" -> AmbientLook(Color(0xFF2DD4BF), Color(0xFF0F766E), Color(0xFF031A17))
        "Развлекательные" -> AmbientLook(Color(0xFFFB923C), Color(0xFFC2410C), Color(0xFF1D0A02))
        "Региональные" -> AmbientLook(Color(0xFF4ADE80), Color(0xFF15803D), Color(0xFF03190B))
        "Инфоканалы" -> AmbientLook(Color(0xFF60A5FA), Color(0xFF1D4ED8), Color.White)
        "Увлечения" -> AmbientLook(Color(0xFF22D3EE), Color(0xFF0E7490), Color(0xFF03181D))
        "ТуганТЕЛ" -> AmbientLook(Color(0xFFFACC15), Color(0xFFB45309), Color(0xFF201502))
        "Телемагазины" -> AmbientLook(Color(0xFFE879F9), Color(0xFFA21CAF), Color.White)
        else -> AmbientLook(Color(0xFF64748B), Color(0xFF334155), Color.White)
    }
}

private fun ambientLook(id: Int): AmbientLook = when (id) {
    GlobusAmbient.items.first { it.fileName == "fireplace.mp4" }.id -> AmbientLook(Color(0xFFFB923C), Color(0xFFB91C1C), Color.White)
    GlobusAmbient.items.first { it.fileName == "summer_beach.mp4" }.id -> AmbientLook(Color(0xFFF59E0B), Color(0xFF0891B2), Color.White)
    GlobusAmbient.items.first { it.fileName == "aurora.mp4" }.id -> AmbientLook(Color(0xFF10B981), Color(0xFF6366F1), Color.White)
    GlobusAmbient.items.first { it.fileName == "snow.mp4" }.id -> AmbientLook(Color(0xFFBAE6FD), Color(0xFF60A5FA), Color(0xFF0B2540))
    GlobusAmbient.items.first { it.fileName == "wheat.mp4" }.id -> AmbientLook(Color(0xFFF6C453), Color(0xFFB7791F), Color(0xFF2A1B02))
    else -> AmbientLook(Color(0xFF475569), Color(0xFF1E1B4B), Color.White)
}

private val customAmbientLooks = listOf(
    AmbientLook(Color(0xFFA78BFA), Color(0xFF6D28D9), Color.White),
    AmbientLook(Color(0xFFF472B6), Color(0xFFBE185D), Color.White),
    AmbientLook(Color(0xFF2DD4BF), Color(0xFF0F766E), Color(0xFF031A17)),
    AmbientLook(Color(0xFF60A5FA), Color(0xFF4338CA), Color.White),
    AmbientLook(Color(0xFFFBBF5A), Color(0xFFC2410C), Color(0xFF261303)),
)

private fun ambientLookFor(channelId: Int): AmbientLook =
    if (channelId >= GlobusAmbient.CUSTOM_ID_BASE) {
        customAmbientLooks[Math.floorMod(channelId - GlobusAmbient.CUSTOM_ID_BASE, customAmbientLooks.size)]
    } else ambientLook(channelId)

private val AmbientAddLook = AmbientLook(Color(0xFF38BDF8), Color(0xFF8B7CF6), Color(0xFF06131D))

@Composable
private fun AmbientShortcutTile(
    modifier: Modifier,
    look: AmbientLook,
    label: String,
    interactionKey: Any,
    focusRequester: FocusRequester,
    onOpen: () -> Unit,
    onFocused: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(2.dp)
    val scale by animateFloatAsState(if (focused) 1.025f else 1f, animationSpec = tween(140), label = "ambient-button-scale")
    val elevation by animateDpAsState(if (focused) 12.dp else 2.dp, animationSpec = tween(140), label = "ambient-button-elevation")
    Column(
        modifier = modifier.height(17.dp).zIndex(if (focused) 3f else 0f)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(elevation, shape, ambientColor = look.start.copy(alpha = if (focused) .9f else .2f), spotColor = look.end.copy(alpha = if (focused) .9f else .25f))
            .clip(shape).background(Brush.linearGradient(listOf(look.start, look.end)))
            .border(if (focused) 1.5.dp else 1.dp, if (focused) Color.White else Color.White.copy(alpha = .24f), shape)
            .focusRequester(focusRequester)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .onPreviewKeyEvent { event ->
                if (event.key == Key.DirectionCenter || event.key == Key.Enter) {
                    if (event.type == KeyEventType.KeyDown) onOpen()
                    true
                } else false
            }
            .focusable()
            .pointerInput(interactionKey) { detectTapGestures(onTap = { onOpen() }) }
            .padding(horizontal = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            label, modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.sp),
            color = look.ink, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip, textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun AmbientShortcutButton(
    channel: Channel,
    modifier: Modifier,
    focusRequester: FocusRequester,
    onOpen: () -> Unit,
    onFocused: () -> Unit
) {
    val look = remember(channel.id) { ambientLookFor(channel.id) }
    AmbientShortcutTile(
        modifier = modifier, look = look, label = channel.name, interactionKey = channel.id,
        focusRequester = focusRequester, onOpen = onOpen, onFocused = onFocused
    )
}

@Composable
private fun AmbientAddButton(
    modifier: Modifier,
    focusRequester: FocusRequester,
    onOpen: () -> Unit
) {
    AmbientShortcutTile(
        modifier = modifier, look = AmbientAddLook, label = "＋ Добавить", interactionKey = "ambient-add",
        focusRequester = focusRequester, onOpen = onOpen, onFocused = {}
    )
}

@Composable
private fun FavoriteActionButton(favorite: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(11.dp)
    val background by animateColorAsState(
        if (favorite) VhsColors.Amber.copy(alpha = .17f) else if (focused) VhsColors.SurfaceRaised else VhsColors.Surface.copy(alpha = .9f),
        label = "favorite-action-background"
    )
    Row(
        modifier = Modifier.height(35.dp).clip(shape).background(background)
            .border(if (focused) 1.5.dp else 1.dp,
                if (focused) Color.White.copy(alpha = .78f) else if (favorite) VhsColors.Amber.copy(alpha = .55f) else VhsColors.BlueSoft.copy(alpha = .22f), shape)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (event.key == Key.DirectionCenter || event.key == Key.Enter) {
                    if (event.type == KeyEventType.KeyDown) onClick()
                    true
                } else false
            }
            .focusable()
            .pointerInput(Unit) { detectTapGestures(onTap = { onClick() }) }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            if (favorite) "★  УБРАТЬ" else "☆  В ИЗБРАННОЕ",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = .65.sp),
            color = if (favorite) VhsColors.Amber else if (focused) Color.White else VhsColors.BlueSoft, maxLines = 1
        )
    }
}

@Composable
private fun ViewModeSwitch(tableView: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.clip(RoundedCornerShape(11.dp))
            .background(VhsColors.Surface.copy(alpha = 0.9f))
            .border(1.dp, VhsColors.BlueSoft.copy(alpha = 0.20f), RoundedCornerShape(11.dp))
            .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ViewModeButton("▦  МОЗАИКА", selected = !tableView, onClick = { onChange(false) })
        ViewModeButton("☰  ТАБЛИЦА", selected = tableView, onClick = { onChange(true) })
    }
}

@Composable
private fun ViewModeButton(label: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val background by animateColorAsState(
        if (selected) VhsColors.Blue else if (focused) VhsColors.SurfaceRaised else Color.Transparent,
        label = "view-mode-background"
    )
    val color = if (selected) Color(0xFF06131D) else if (focused) Color.White else VhsColors.TextSecondary
    Box(
        modifier = Modifier.height(29.dp).clip(RoundedCornerShape(8.dp)).background(background)
            .then(if (focused && !selected) Modifier.border(1.dp, VhsColors.BlueSoft.copy(alpha = .65f), RoundedCornerShape(8.dp)) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (event.key == Key.DirectionCenter || event.key == Key.Enter) {
                    if (event.type == KeyEventType.KeyDown) onClick()
                    true
                } else false
            }
            .focusable()
            .pointerInput(Unit) { detectTapGestures(onTap = { onClick() }) }
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.75.sp), color = color, maxLines = 1)
    }
}

@Composable
private fun GlobusChannelTable(
    modifier: Modifier,
    groups: List<ChannelGroup>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    focusRequesters: MutableMap<Int, FocusRequester>,
    onChannelClick: (Channel) -> Unit,
    onFocus: (Channel, Boolean) -> Unit
) {
    val rows = remember(groups) { groups.flatMap { it.channels } }
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier.clip(shape)
            .background(Brush.verticalGradient(listOf(Color(0xFF10283A), Color(0xFF0A1A28), Color(0xFF07131E))))
            .border(1.dp, Brush.linearGradient(listOf(VhsColors.Blue.copy(alpha = .48f), VhsColors.Violet.copy(alpha = .30f), Color.White.copy(alpha = .08f))), shape)
    ) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(2.dp).background(Brush.horizontalGradient(listOf(VhsColors.Blue, VhsColors.Violet, VhsColors.Teal, Color.Transparent))))
            Row(
                modifier = Modifier.fillMaxWidth().background(Brush.horizontalGradient(listOf(VhsColors.Blue.copy(alpha = .12f), VhsColors.Violet.copy(alpha = .05f), Color.Transparent)))
                    .padding(horizontal = 22.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.15.sp)
                Spacer(Modifier.width(10.dp))
                Text("№", Modifier.width(46.dp), style = style, color = VhsColors.BlueSoft)
                Text("КАНАЛ", Modifier.weight(1f), style = style, color = VhsColors.BlueSoft)
                Text("ГРУППА", Modifier.width(220.dp), style = style, color = VhsColors.TextMuted)
                Text("СТАТУС", Modifier.width(140.dp), style = style, color = VhsColors.TextMuted)
                Text("★", Modifier.width(36.dp), style = style.copy(fontSize = 15.sp), color = VhsColors.Amber)
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = .07f)))
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(top = 6.dp, bottom = 10.dp)
            ) {
                lazyItemsIndexed(rows, key = { _, channel -> "table-${channel.id}" }) { index, channel ->
                    ChannelTableRow(
                        index = index, channel = channel,
                        focusRequester = focusRequesters.getOrPut(channel.id) { FocusRequester() },
                        onClick = { onChannelClick(channel) },
                        onFocusChange = { onFocus(channel, it) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ChannelTableRow(
    index: Int, channel: Channel, focusRequester: FocusRequester,
    onClick: () -> Unit, onFocusChange: (Boolean) -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val accent = VhsColors.ChannelAccents[Math.floorMod(channel.id - 1, VhsColors.ChannelAccents.size)]
    val background by animateColorAsState(
        if (focused) accent.copy(alpha = 0.28f) else if (index % 2 == 0) Color.White.copy(alpha = 0.018f) else Color.Transparent,
        label = "table-row-background"
    )
    val shape = RoundedCornerShape(11.dp)
    val (status, statusColor) = when {
        channel.health == 1 -> "ОНЛАЙН" to VhsColors.Green
        channel.health == -1 -> "НЕ ОТВЕЧАЕТ" to VhsColors.Rose
        channel.standaloneMode -> "?" to VhsColors.TextMuted
        channel.running -> "LIVE" to VhsColors.Green
        channel.onDemand -> "ПО ЗАПРОСУ" to VhsColors.BlueSoft
        else -> "НЕДОСТУПЕН" to VhsColors.TextMuted
    }
    val row = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp).height(52.dp).clip(shape)
        .background(background)
        .then(if (focused) Modifier.border(1.2.dp, accent.copy(alpha = .78f), shape) else Modifier)
        .focusRequester(focusRequester)
        .onFocusChanged {
            focused = it.isFocused
            onFocusChange(it.isFocused)
        }
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
        .padding(horizontal = 12.dp)
    Row(row, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(3.dp).height(23.dp).clip(CircleShape).background(if (focused) accent else accent.copy(alpha = .32f)))
        Spacer(Modifier.width(7.dp))
        Text(channel.channelNumber.toString().padStart(2, '0'), Modifier.width(46.dp),
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, fontWeight = FontWeight.Bold), color = if (focused) Color.White else accent)
        Text(channel.name, Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium),
            color = if (focused) Color.White else VhsColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(channel.groupTitle ?: "Без группы", Modifier.width(220.dp),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), color = VhsColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.width(140.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(statusColor))
            Spacer(Modifier.width(7.dp))
            Text(status, style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = .45.sp), color = statusColor, maxLines = 1)
        }
        Text(if (channel.favorite) "★" else "☆", Modifier.width(36.dp),
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, fontWeight = FontWeight.Bold),
            color = if (channel.favorite) VhsColors.Amber else Color.White.copy(alpha = .17f), textAlign = TextAlign.Center)
    }
}

@Composable
private fun GroupTabs(
    tabs: List<GroupTab>,
    selectedId: String,
    onFocusState: (String, Boolean) -> Unit,
    onSelect: (String) -> Unit,
    focusRequesters: MutableMap<String, FocusRequester>,
    showGroupsLabel: Boolean = true
) {
    val tabsScroll = rememberScrollState()
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(tabsScroll),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        tabs.forEach { tab ->
            val selected = tab.id == selectedId
            var focused by remember(tab.id) { mutableStateOf(false) }
            val tabFocusRequester = focusRequesters.getOrPut(tab.id) { FocusRequester() }
            val interactionSource = remember(tab.id) { MutableInteractionSource() }
            val look = genreLook(tab.id) ?: AmbientLook(Color(0xFF64748B), Color(0xFF334155), Color.White)
            val alpha = if (selected) 1f else .50f
            val labelColor = if (selected) look.ink else Color.White.copy(alpha = .88f)
            val scale by animateFloatAsState(if (focused) 1.025f else 1f, animationSpec = tween(140), label = "category-strip-scale")
            val elevation by animateDpAsState(if (focused) 10.dp else 1.dp, animationSpec = tween(140), label = "category-strip-elevation")
            Row(
                modifier = Modifier
                    .width(148.dp).height(17.dp).zIndex(if (focused) 3f else 0f)
                    .graphicsLayer { scaleX = scale; scaleY = scale }
                    .shadow(elevation, RoundedCornerShape(2.dp), ambientColor = look.start.copy(alpha = if (focused) .9f else .15f), spotColor = look.end.copy(alpha = if (focused) .9f else .15f))
                    .clip(RoundedCornerShape(2.dp))
                    .background(Brush.linearGradient(listOf(look.start.copy(alpha = alpha), look.end.copy(alpha = alpha))))
                    .border(if (focused) 1.5.dp else 1.dp, if (focused) Color.White else Color.White.copy(alpha = if (selected) .30f else .16f), RoundedCornerShape(2.dp))
                    .focusRequester(tabFocusRequester)
                    .onFocusChanged {
                        focused = it.isFocused
                        onFocusState(tab.id, it.isFocused)
                    }
                    .onPreviewKeyEvent { event ->
                        if (event.key == Key.DirectionCenter || event.key == Key.Enter) {
                            if (event.type == KeyEventType.KeyDown) onSelect(tab.id)
                            true
                        } else false
                    }
                    .focusable()
                    .pointerInput(tab.id) { detectTapGestures(onTap = { onSelect(tab.id) }) }
                    .padding(horizontal = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Text(
                    text = tab.label,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.1.sp
                    ), color = labelColor, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = tab.count.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                    color = labelColor.copy(alpha = .74f), maxLines = 1, softWrap = false
                )
            }
        }
        if (showGroupsLabel) Text(
            text = "ГРУППЫ  →",
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.4.sp
            ),
            color = VhsColors.TextMuted
        )
    }
}

@Composable
private fun ChannelSectionHeader(group: ChannelGroup) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 1.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(4.dp)
                .height(23.dp)
                .clip(CircleShape)
                .background(group.accent)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = group.title,
            style = MaterialTheme.typography.titleLarge.copy(
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.1).sp
            ),
            color = VhsColors.TextPrimary
        )
        Spacer(Modifier.width(9.dp))
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(group.accent.copy(alpha = 0.15f))
                .border(1.dp, group.accent.copy(alpha = 0.32f), CircleShape)
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(
                text = group.channels.size.toString(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = group.accent
            )
        }
        Spacer(Modifier.width(11.dp))
        Text(
            text = group.subtitle,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
            color = VhsColors.TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun GlobusStandaloneHeader(total: Int, live: Int, contextLabel: String, onSettings: (() -> Unit)?,
                                   onCameras: (() -> Unit)?,
                                   checking: Boolean, checkDone: Int, checkTotal: Int, onCheck: (() -> Unit)?,
                                   tableView: Boolean, onViewChange: ((Boolean) -> Unit)?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Globus-TV", style = MaterialTheme.typography.titleLarge.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp), color = VhsColors.TextPrimary, maxLines = 1, softWrap = false)
        }
        Spacer(Modifier.width(12.dp))
        Box(Modifier.width(1.dp).height(30.dp).background(VhsColors.BlueSoft.copy(alpha = 0.28f)))
        Spacer(Modifier.width(12.dp))
        if (onCheck != null) {
            Box(Modifier.clip(CircleShape)
                .border(1.dp, if (checking) VhsColors.Amber.copy(alpha = .6f) else VhsColors.Green.copy(alpha = .52f), CircleShape)
                .clickable(enabled = !checking, onClick = onCheck).padding(horizontal = 13.dp, vertical = 9.dp)) {
                Text(if (checking) "ПРОВЕРКА  $checkDone/$checkTotal" else "✓  ПРОВЕРИТЬ КАНАЛЫ",
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold),
                    color = if (checking) VhsColors.Amber else VhsColors.Green, maxLines = 1, softWrap = false)
            }
            Spacer(Modifier.width(8.dp))
        }
        if (onSettings != null) {
            Box(Modifier.clip(CircleShape).border(1.dp, VhsColors.Blue.copy(alpha = .46f), CircleShape)
                .clickable(enabled = !checking, onClick = onSettings).padding(horizontal = 13.dp, vertical = 9.dp)) {
                Text("⚙  ИСТОЧНИКИ", style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold), color = VhsColors.BlueSoft, maxLines = 1, softWrap = false)
            }
        }
        if (onCameras != null) {
            Spacer(Modifier.width(8.dp))
            Box(Modifier.clip(CircleShape).border(1.dp, VhsColors.Teal.copy(alpha = .46f), CircleShape)
                .clickable(enabled = !checking, onClick = onCameras).padding(horizontal = 13.dp, vertical = 9.dp)) {
                Text("◉  КАМЕРЫ", style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold), color = VhsColors.Teal, maxLines = 1, softWrap = false)
            }
        }
        if (onViewChange != null) {
            Spacer(Modifier.width(10.dp))
            ViewModeSwitch(tableView = tableView, onChange = onViewChange)
        }
    }
}

@Composable
private fun GridHeader(total: Int, live: Int, standalone: Boolean = false, contextLabel: String = "",
                        onSettings: (() -> Unit)? = null, onCameras: (() -> Unit)? = null, checking: Boolean = false,
                        checkDone: Int = 0, checkTotal: Int = 0, onCheck: (() -> Unit)? = null,
                        tableView: Boolean = false, onViewChange: ((Boolean) -> Unit)? = null) {
    var clock by remember { mutableStateOf(currentTime()) }
    LaunchedEffect(Unit) {
        while (true) {
            clock = currentTime()
            delay(15_000)
        }
    }
    if (standalone) {
        GlobusStandaloneHeader(total, live, contextLabel, onSettings, onCameras, checking, checkDone, checkTotal, onCheck, tableView, onViewChange)
        return
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Brand tile echoes the blue/violet accents used by channel cards.
        Box(
            modifier = Modifier
                .size(56.dp)
                .shadow(14.dp, RoundedCornerShape(17.dp), ambientColor = VhsColors.Blue, spotColor = VhsColors.Violet)
                .clip(RoundedCornerShape(17.dp))
                .background(Brush.linearGradient(listOf(VhsColors.Blue, VhsColors.Violet))),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (standalone) "G" else "AV",
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.6).sp
                ),
                color = Color(0xFF06131D)
            )
        }
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (standalone) "Globus-TV" else "VHS-Sat",
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = 36.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.6).sp
                    ),
                    color = VhsColors.TextPrimary
                )
                Spacer(Modifier.width(12.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(VhsColors.Blue.copy(alpha = 0.15f))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = if (standalone) "МОИ ИСТОЧНИКИ" else "ON DEMAND",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp
                        ),
                        color = VhsColors.BlueSoft
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (standalone) (contextLabel.ifBlank { "Плейлисты и открытые каналы прямо на телевизоре" })
                    else "Эфирное ТВ · канал запускается, когда вы его выбираете",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                color = VhsColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(Modifier.width(14.dp))

        StatusPill(
            label = if (standalone) {
                when { checking -> "●  ПРОВЕРКА  $checkDone/$checkTotal"; live > 0 -> "●  ОНЛАЙН  $live"
                    else -> "●  НЕ ПРОВЕРЕНО" }
            } else if (live > 0) "●  LIVE  $live" else "●  ЭФИР ГОТОВ",
            color = if (standalone) (if (checking) VhsColors.Amber else if (live > 0) VhsColors.Green else VhsColors.TextMuted)
                else if (live > 0) VhsColors.Green else VhsColors.BlueSoft
        )
        Spacer(Modifier.width(10.dp))
        StatusPill(label = "$total КАНАЛОВ", color = VhsColors.TextSecondary)
        if (standalone && onSettings != null) {
            Spacer(Modifier.width(10.dp))
            Box(
                modifier = Modifier.clip(CircleShape).background(VhsColors.Blue.copy(alpha = 0.0f))
                    .border(1.dp, VhsColors.Blue.copy(alpha = 0.42f), CircleShape)
                    .clickable(onClick = onSettings).padding(horizontal = 13.dp, vertical = 8.dp)
            ) {
                Text("⚙  ИСТОЧНИКИ", style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold), color = VhsColors.BlueSoft)
            }
        }
        if (standalone && onCheck != null) {
            Spacer(Modifier.width(10.dp))
            Box(
                modifier = Modifier.clip(CircleShape)
                    .border(1.dp, if (checking) VhsColors.Amber.copy(alpha = .55f) else VhsColors.Green.copy(alpha = .46f), CircleShape)
                    .clickable(enabled = !checking, onClick = onCheck).padding(horizontal = 13.dp, vertical = 8.dp)
            ) {
                Text(if (checking) "ПРОВЕРКА КАНАЛОВ  $checkDone/$checkTotal" else "✓  ПРОВЕРИТЬ КАНАЛЫ",
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold),
                    color = if (checking) VhsColors.Amber else VhsColors.Green, maxLines = 1)
            }
        }
        if (!standalone) {
        Spacer(Modifier.width(20.dp))
        Column(modifier = Modifier.width(112.dp), horizontalAlignment = Alignment.End) {
            Text(
                text = clock,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = 28.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = VhsColors.TextPrimary,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = if (standalone) "НА ТВ" else "ПО ЗАПРОСУ",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.05.sp
                ),
                color = if (standalone) VhsColors.Teal else VhsColors.BlueSoft,
                maxLines = 1,
                softWrap = false
            )
        }
        }
    }
}

private fun currentTime(): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

@Composable
private fun StatusPill(label: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.11f))
            .border(1.dp, color.copy(alpha = 0.28f), CircleShape)
            .padding(horizontal = 13.dp, vertical = 8.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            ),
            color = color
        )
    }
}

@Composable
private fun ChannelCard(
    channel: Channel,
    logoUrl: String?,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    reorderMode: Boolean,
    isMoving: Boolean,
    onFocusChange: (Boolean) -> Unit = {},
    onLeftAtEdge: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null
) {
    val accent = VhsColors.ChannelAccents[Math.floorMod(channel.id - 1, VhsColors.ChannelAccents.size)]
    var focused by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var okHeld by remember { mutableStateOf(false) }
    var longPressFired by remember { mutableStateOf(false) }
    var holdJob by remember { mutableStateOf<Job?>(null) }
    val shape = RoundedCornerShape(19.dp)

    LaunchedEffect(reorderMode) {
        if (reorderMode) {
            okHeld = false
            longPressFired = false
            holdJob?.cancel()
            holdJob = null
        }
    }

    val scale by animateFloatAsState(
        targetValue = if (isMoving) 1.095f else if (focused) 1.06f else 1f,
        animationSpec = tween(durationMillis = 130),
        label = "channel-card-scale"
    )
    val elevation by animateDpAsState(
        targetValue = if (isMoving) 36.dp else if (focused) 22.dp else 3.dp,
        animationSpec = tween(durationMillis = 130),
        label = "channel-card-elevation"
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            isMoving -> VhsColors.Amber
            focused -> lerp(accent, Color.White, 0.50f)
            else -> accent.copy(alpha = 0.24f)
        },
        animationSpec = tween(durationMillis = 130),
        label = "channel-card-border"
    )

    val cardStart = lerp(Color(0xFF102633), accent, 0.42f)
    val cardBrush = Brush.linearGradient(
        colors = listOf(cardStart, lerp(Color(0xFF0D1D29), accent, 0.13f), Color(0xFF0A1621))
    )

    val (statusLabel, statusColor) = if (isMoving) {
        "ПЕРЕМЕЩЕНИЕ" to VhsColors.Amber
    } else if (channel.health == 1) {
        "ОНЛАЙН" to VhsColors.Green
    } else if (channel.health == -1) {
        "НЕ ОТВЕЧАЕТ" to VhsColors.Rose
    } else if (channel.standaloneMode) {
        "?" to VhsColors.TextMuted
    } else when {
        channel.running -> "LIVE" to VhsColors.Green
        channel.onDemand -> "ПО ЗАПРОСУ" to VhsColors.BlueSoft
        else -> "НЕДОСТУПЕН" to VhsColors.TextMuted
    }
    val typeLabel = when (channel.sourceType) {
        "iptv" -> "IPTV"
        "ambient" -> "ATMO"
        "camera" -> "КАМЕРА"
        "folder" -> "МЕДИАТЕКА"
        "mosaic" -> "МОЗАИКА"
        else -> "КАНАЛ"
    }
    val hint = when {
        isMoving -> "OK — сохранить"
        channel.health == 1 -> channel.healthDetail ?: "Проверен · поток отвечает"
        channel.health == -1 -> channel.healthDetail ?: "Поток не отвечает"
        channel.standaloneMode -> "OK — открыть поток"
        channel.running -> channel.epgNow ?: "Сейчас в эфире"
        focused && channel.onDemand -> "OK — смотреть"
        channel.onDemand -> "Доступен"
        else -> "Недоступен"
    }

    var modifier = Modifier
        .fillMaxWidth()
        .aspectRatio(1.38f)
        .zIndex(if (isMoving) 6f else if (focused) 2f else 0f)
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .shadow(
            elevation = elevation,
            shape = shape,
            clip = false,
            ambientColor = if (isMoving) VhsColors.Amber.copy(alpha = 0.95f) else if (focused) accent.copy(alpha = 0.75f) else Color.Black,
            spotColor = if (isMoving) VhsColors.Amber.copy(alpha = 0.95f) else if (focused) accent.copy(alpha = 0.85f) else Color.Black
        )
        .clip(shape)
        .background(cardBrush)
        .border(if (isMoving) 3.2.dp else if (focused) 2.5.dp else 1.dp, borderColor, shape)
    if (focusRequester != null) {
        modifier = modifier.focusRequester(focusRequester)
    }
    modifier = modifier
        .onFocusChanged {
            focused = it.isFocused
            onFocusChange(it.isFocused)
        }
        .onPreviewKeyEvent { event ->
            if (reorderMode) return@onPreviewKeyEvent false
            if (onLeftAtEdge != null && event.key == Key.DirectionLeft) {
                if (event.type == KeyEventType.KeyDown) onLeftAtEdge()
                return@onPreviewKeyEvent true
            }
            if (event.key != Key.DirectionCenter && event.key != Key.Enter) {
                return@onPreviewKeyEvent false
            }
            when (event.type) {
                KeyEventType.KeyDown -> {
                    // Held remote sends repeated KeyDown events. Once the hold
                    // fired, ignore repeats until KeyUp; otherwise a repeat would
                    // look like a fresh short press and release would open a channel.
                    if (longPressFired) return@onPreviewKeyEvent true
                    if (!okHeld) {
                        okHeld = true
                        longPressFired = false
                        holdJob?.cancel()
                        holdJob = scope.launch {
                            delay(LONG_PRESS_REORDER_MS)
                            if (okHeld && !reorderMode) {
                                longPressFired = true
                                onLongPress()
                            }
                        }
                    }
                    true
                }
                KeyEventType.KeyUp -> {
                    if (okHeld) {
                        okHeld = false
                        holdJob?.cancel()
                        holdJob = null
                        if (!longPressFired) onClick()
                        longPressFired = false
                    }
                    true
                }
                else -> true
            }
        }
        // Custom hardware-key handling above (tap vs 450 ms hold); pointer/touch
        // remains a normal tap. Avoid .clickable here because it would also
        // activate on DPAD_CENTER independently of the long-press state machine.
        .focusable()
        .pointerInput(channel.id) {
            detectTapGestures(onTap = { onClick() })
        }

    Box(modifier = modifier) {
        // Oversized translucent channel number as a subtle watermark.
        Text(
            text = channel.channelNumber.toString(),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .offset(x = 9.dp, y = 16.dp),
            style = MaterialTheme.typography.displayLarge.copy(
                fontSize = 82.sp,
                fontWeight = FontWeight.Black,
                lineHeight = 82.sp
            ),
            color = accent.copy(alpha = if (logoUrl == null) 0.10f else 0.055f),
            maxLines = 1
        )

        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .width(3.5.dp)
                            .height(26.dp)
                            .clip(CircleShape)
                            .background(accent)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(
                            text = channel.channelNumber.toString().padStart(2, '0'),
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.5.sp
                            ),
                            color = lerp(accent, Color.White, 0.35f)
                        )
                        Text(
                            text = typeLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 8.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.85.sp
                            ),
                            color = VhsColors.TextSecondary
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (channel.favorite) {
                        Text("★", style = MaterialTheme.typography.titleMedium.copy(fontSize = 19.sp, fontWeight = FontWeight.Bold), color = VhsColors.Amber)
                        Spacer(Modifier.width(4.dp))
                    }
                    // Channel identity belongs at the top right; health status moves below.
                    if (logoUrl != null) {
                        AsyncImage(
                            model = logoUrl,
                            contentDescription = channel.name,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.height(34.dp).widthIn(max = 92.dp)
                        )
                    }
                }
            }

            Column {
                Text(
                    text = channel.name,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 22.sp,
                        letterSpacing = (-0.2).sp
                    ),
                    color = VhsColors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(5.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().height(38.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // The explanatory line already carries health/unknown state.
                    // No separate decorative status or play pill on mosaic cards.
                    Text(
                        text = hint,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 10.sp,
                            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Normal
                        ),
                        color = if (focused) Color.White else VhsColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayGlyph(accent: Color, focused: Boolean) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(if (focused) accent else accent.copy(alpha = 0.18f))
            .border(1.dp, accent.copy(alpha = if (focused) 0.9f else 0.32f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "▶",
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
            color = if (focused) Color(0xFF06131D) else lerp(accent, Color.White, 0.24f)
        )
    }
}

@Composable
private fun CardStatusPill(label: String, color: Color) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.32f), CircleShape)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (label == "LIVE") {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 7.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.35.sp
            ),
            color = color,
            maxLines = 1
        )
    }
}

@Composable
private fun EmptyGridState(
    modifier: Modifier = Modifier,
    title: String = "Нет каналов",
    detail: String = "Проверьте сервер в приложении или на вкладке «Каналы»"
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(84.dp)
                    .clip(RoundedCornerShape(25.dp))
                    .background(Brush.linearGradient(listOf(VhsColors.Blue, VhsColors.Violet))),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "AV",
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontSize = 34.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = (-0.8).sp
                    ),
                    color = Color(0xFF06131D)
                )
            }
            Spacer(Modifier.height(22.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                color = VhsColors.TextPrimary
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyLarge,
                color = VhsColors.TextSecondary
            )
        }
    }
}

@Composable
private fun GridFooter(liveCount: Int, reorderName: String? = null, standalone: Boolean = false,
                       totalCount: Int = liveCount, canReorder: Boolean = true) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (reorderName != null) {
            KeyHint("◀ ▶ ▲ ▼", "переместить канал")
            Spacer(Modifier.width(14.dp))
            KeyHint("OK", "сохранить порядок")
            Spacer(Modifier.width(14.dp))
            KeyHint("Back", "отменить")
            Text(
                text = "Перемещается: $reorderName",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = VhsColors.Amber,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End
            )
        } else {
            KeyHint("OK", "смотреть")
            Spacer(Modifier.width(16.dp))
            KeyHint("◀ ▶ ▲ ▼", "выбрать канал")
            Spacer(Modifier.width(16.dp))
            if (canReorder) KeyHint("OK · ЗАЖАТЬ", "переместить канал")
            Spacer(Modifier.weight(1f))
            Text(
                text = if (standalone) "$liveCount онлайн из $totalCount · MENU/INFO — ★ избранное"
                    else if (liveCount > 0) "$liveCount в эфире · остальные запустятся при выборе"
                    else "Каналы запускаются только при выборе",
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                color = VhsColors.TextMuted,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun KeyHint(key: String, action: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(7.dp))
                .background(VhsColors.SurfaceRaised)
                .border(1.dp, VhsColors.Blue.copy(alpha = 0.22f), RoundedCornerShape(7.dp))
                .padding(horizontal = 9.dp, vertical = 4.dp)
        ) {
            Text(
                text = key,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp
                ),
                color = VhsColors.BlueSoft
            )
        }
        Spacer(Modifier.width(7.dp))
        Text(
            text = action,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
            color = VhsColors.TextSecondary
        )
    }
}
