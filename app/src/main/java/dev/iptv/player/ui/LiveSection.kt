package dev.iptv.player.ui

import android.annotation.SuppressLint

import dev.iptv.player.R
import androidx.compose.ui.platform.LocalContext

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import dev.iptv.player.data.BrowseChoice
import dev.iptv.player.data.LiveSort
import dev.iptv.player.data.ProfileStore
import dev.iptv.player.data.Setting
import dev.iptv.player.data.browseChoice
import dev.iptv.player.data.browseKey
import dev.iptv.player.data.cachedBrowseChoice
import dev.iptv.player.data.cachedLiveSort
import dev.iptv.player.data.recentStreams
import dev.iptv.player.data.saveBrowseChoice
import dev.iptv.player.data.saveBrowseChoiceAsync
import dev.iptv.player.data.saveLiveSortAsync
import dev.iptv.player.data.sortChannels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import dev.iptv.player.data.Category
import dev.iptv.player.data.Content
import dev.iptv.player.data.ContentType
import dev.iptv.player.data.EpgEntry
import dev.iptv.player.data.Playlist
import dev.iptv.player.data.Repository
import dev.iptv.player.data.Stream
import dev.iptv.player.data.favoriteKey
import dev.iptv.player.epg.Catchup
import dev.iptv.player.epg.Programme
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.delay

private const val ALL = "*"
private const val RECENT = "~recent"
private const val GROUP_PREFIX = "~group:"
private const val FAVS = "~favorites"
private const val PREVIEW_DEBOUNCE_MS = 650L

@Composable
fun LiveSection(repo: Repository, playlist: Playlist, actions: HomeActions, onSearch: () -> Unit = {}, onRecordings: () -> Unit = {}, focusTrigger: Int = 0) {
    val profileId by ProfileStore.activeIdFlow.collectAsState()
    val choiceKey = remember(profileId, playlist.id) { browseKey(profileId, playlist.id, ContentType.LIVE) }
    val initialLoad = remember(playlist.id, choiceKey) {
        val cached = repo.cachedContent(playlist, ContentType.LIVE) ?: return@remember Load.Loading
        val choice = cachedBrowseChoice(choiceKey) ?: return@remember Load.Loading
        Load.Ok(cached to choice)
    }
    // Lint misses the direct ProduceStateScope.value assignment in this producer.
    @SuppressLint("ProduceStateDoesNotAssignValue")
    val state by produceState<Load<Pair<Content, BrowseChoice>>>(initialLoad, playlist.id, choiceKey) {
        value = loadCatching { repo.content(playlist, ContentType.LIVE) to repo.settings.browseChoice(choiceKey) }
    }
    when (val s = state) {
        Load.Loading -> Box(Modifier.fillMaxSize().padding(start = 84.dp, top = 20.dp, end = 28.dp)) { LoadingState() }
        is Load.Err -> Box(Modifier.fillMaxSize().padding(start = 84.dp, top = 20.dp, end = 28.dp)) { ErrorState(s.message) }
        is Load.Ok -> LiveBrowser(repo, playlist, s.value.first, s.value.second, choiceKey, actions, onSearch, onRecordings, focusTrigger = focusTrigger)
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun LiveBrowser(
    repo: Repository,
    playlist: Playlist,
    content: Content,
    initialChoice: BrowseChoice,
    choiceKey: String,
    actions: HomeActions,
    onSearch: () -> Unit,
    onRecordings: () -> Unit,
    focusTrigger: Int = 0,
) {
    val uiContext = LocalContext.current
    val loadedCategory = initialChoice.category.ifEmpty { ALL }
    val loadedSort = cachedLiveSort()
        ?: LiveSort.entries.firstOrNull { it.name == initialChoice.sort }
        ?: LiveSort.DEFAULT
    val storedSortName by repo.settings.flow(Setting.LiveSortOrder).collectAsState(initial = loadedSort.name)
    val sort = LiveSort.entries.firstOrNull { it.name == storedSortName } ?: loadedSort
    var selected by rememberSaveable(choiceKey, loadedCategory) { mutableStateOf(loadedCategory) }
    var lastSavedCategory by remember(choiceKey, loadedCategory) { mutableStateOf(loadedCategory) }
    LaunchedEffect(choiceKey, selected, sort) {
        if (selected != lastSavedCategory) {
            lastSavedCategory = selected
            repo.settings.saveBrowseChoice(choiceKey, selected, sort.name)
        }
    }
    val rules = actions.rules
    val history by repo.history.entries.collectAsState(initial = repo.history.cachedEntries().orEmpty())
    // Hidden channels/categories and adult names are removed; locked categories stay listed (with a lock).
    val base = remember(content, rules.hiddenChannels, rules.hiddenCategories, rules.hideAdult) {
        rules.filterBase(playlist, ContentType.LIVE, content)
    }
    val visible = remember(base, rules.lockedCategories, rules.unlocked) { rules.unlockedItems(playlist, ContentType.LIVE, base.items) }
    val recent = remember(history, visible) { recentStreams(history.filter { it.type == ContentType.LIVE }, visible, playlist.id) }
    val favs = remember(visible, actions.favorites) { visible.filter { favoriteKey(playlist, it) in actions.favorites } }
    val counts = remember(base) { base.items.groupingBy { it.categoryId }.eachCount() }
    // User groups ("Gruplarım") sit under Favorites; channels keep the order they were added in.
    val groupItems = remember(visible, actions.groups) {
        val byKey = visible.associateBy { favoriteKey(playlist, it) }
        actions.groups.associate { g -> (GROUP_PREFIX + g.id) to g.keys.mapNotNull(byKey::get) }
    }
    val categories = remember(uiContext, base, recent.size, favs.size, actions.groups) {
        listOf(
            Category(ALL, uiContext.getString(R.string.ui_all)),
            Category(RECENT, uiContext.getString(R.string.ui_cat_recent)),
            Category(FAVS, uiContext.getString(R.string.ui_favorites)),
        ) + actions.groups.map { Category(GROUP_PREFIX + it.id, it.name) } +
            base.categories.filter { (counts[it.id] ?: 0) > 0 }
    }
    if (categories.none { it.id == selected }) selected = ALL
    val isSpecial = selected == ALL || selected == RECENT || selected == FAVS || selected.startsWith(GROUP_PREFIX)
    if (!isSpecial && rules.isCategoryLocked(playlist, ContentType.LIVE, selected)) selected = ALL
    val items = remember(base, visible, recent, favs, groupItems, selected, sort, rules.lockedCategories, rules.unlocked) {
        sortChannels(
            when (selected) {
                ALL -> visible
                RECENT -> recent
                FAVS -> favs
                in groupItems -> groupItems[selected].orEmpty()
                else -> base.items.filter { it.categoryId == selected }
            },
            sort,
        )
    }
    val categoryName = categories.firstOrNull { it.id == selected }?.name ?: uiContext.getString(R.string.ui_all)
    val listState = rememberLazyListState()
    val catState = rememberLazyListState(initialFirstVisibleItemIndex = (categories.indexOfFirst { it.id == selected } - 3).coerceAtLeast(0))
    val itemFocus = remember { FocusRequester() }
    val categoryFocus = remember { SafeFocusRequester() }
    val firstVisibleFocus = remember { SafeFocusRequester() }
    val watchFocus = remember { SafeFocusRequester() }
    val searchFocus = remember { FocusRequester() }
    val recordingsFocus = remember { FocusRequester() }
    val sortFocus = remember { FocusRequester() }
    val catVisible = { catState.layoutInfo.visibleItemsInfo.any { it.key == selected } }
    // Entering the list (Right from the categories, Left from the preview) lands on the last focused channel
    // when it is on screen, else the top visible one. (Modifier.focusRestorer crashed inside lazy lists.)
    var lastFocusedIndex by remember(selected, sort) { mutableIntStateOf(-1) }
    val firstVisible by remember(listState, items) {
        derivedStateOf {
            visibleEntryIndex(listState.layoutInfo.visibleItemsInfo.map { it.index }, items.size, lastFocusedIndex)
        }
    }
    // OK on a category moves focus into its channel list (like pressing Right), starting at the top.
    var jumpToList by remember { mutableIntStateOf(0) }
    LaunchedEffect(jumpToList) {
        if (jumpToList == 0) return@LaunchedEffect
        withFrameNanos { }
        if (items.isEmpty()) return@LaunchedEffect
        lastFocusedIndex = 0
        listState.scrollToItem(0)
        withFrameNanos { }
        firstVisibleFocus.requestFocus()
    }
    var focused by remember { mutableStateOf<Stream?>(null) }
    var epg by remember { mutableStateOf<List<EpgEntry>>(emptyList()) }
    val epgSvc = rememberEpg()
    val gen by epgSvc.generation.collectAsState()
    val nowSec by rememberNowSec(60_000)
    var showMatch by remember { mutableStateOf(false) }
    var showPast by remember { mutableStateOf(false) }
    val preview = rememberLivePreview(repo)

    val restore = actions.restore
    val restoreIndex = restore.itemId?.let { id -> items.indexOfFirst { it.id == id } } ?: -1
    LaunchedEffect(Unit) {
        if (restoreIndex >= 0) {
            listState.scrollToItem(restoreIndex)
            withFrameNanos { }
            runCatching { itemFocus.requestFocus() }
        } else if (restore.initial) {
            withFrameNanos { }
            categoryFocus.requestFocus()
        }
        if (restore.itemId != null || restore.initial) restore.done()
    }
    LaunchedEffect(focusTrigger) {
        if (focusTrigger > 0) {
            withFrameNanos { }
            if (catVisible() && categoryFocus.isAttached) categoryFocus.requestFocus()
            else runCatching { searchFocus.requestFocus() }
        }
    }
    LaunchedEffect(playlist.id) { epgSvc.requestFresh(playlist) }
    LaunchedEffect(focused, gen) {
        epg = emptyList()
        val f = focused ?: return@LaunchedEffect
        delay(350)
        epg = epgSvc.nowAndNext(playlist.id, f, 2).map { EpgEntry(it.title, it.start, it.stop, it.description) }
            .ifEmpty { runCatching { repo.shortEpg(playlist, f) }.getOrDefault(emptyList()) }
    }
    // The preview follows the focused channel; the delay keeps fast scrolling from hammering the provider.
    LaunchedEffect(focused, preview) {
        val f = focused ?: return@LaunchedEffect
        delay(PREVIEW_DEBOUNCE_MS)
        preview?.play(f)
    }
    fun openFullscreen(i: Int) {
        // Free the preview's connection before the full player opens (many panels allow one stream).
        preview?.release()
        actions.open(items, i)
    }

    val hScrim = remember {
        Brush.horizontalGradient(
            0f to Color(0xFF07080A),
            0.28f to Color(0xE607080A),
            0.56f to Color(0x4D07080A),
            1f to Color(0x1A07080A),
        )
    }
    val vScrim = remember {
        Brush.verticalGradient(
            0f to Color.Transparent,
            0.6f to Color(0xB307080A),
            1f to Color(0xFF07080A),
        )
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF07080A))) {
        val previewBox = Modifier.align(Alignment.TopEnd).fillMaxWidth(0.58f).aspectRatio(16f / 9f)
        LivePreviewBackdrop(preview, previewBox)
        Box(previewBox.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
            Box(Modifier.fillMaxSize().background(hScrim))
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.48f).background(vScrim))
        }
        Column(Modifier.fillMaxSize().padding(start = 48.dp, top = 74.dp, end = 48.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(uiContext.getString(R.string.ui_live_tv), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Palette.Text)
                Text(
                    "$categoryName · ${uiContext.getString(R.string.ui_channel_count, items.size)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                HeaderButton(
                    uiContext.getString(R.string.ui_search),
                    Icons.Rounded.Search,
                    onSearch,
                    Modifier.focusRequester(searchFocus).focusProperties {
                        up = actions.menuFocus()
                        left = actions.menuFocus()
                        right = recordingsFocus
                        down = firstVisibleFocus.target
                    },
                )
                HeaderButton(
                    uiContext.getString(R.string.play_section_recordings),
                    Icons.Rounded.FiberManualRecord,
                    onRecordings,
                    Modifier.focusRequester(recordingsFocus).focusProperties {
                        up = actions.menuFocus()
                        left = searchFocus
                        right = sortFocus
                        down = firstVisibleFocus.target
                    },
                )
                DropdownButton(
                    uiContext.getString(R.string.ui_sort),
                    LiveSort.entries.map { it to liveSortLabel(uiContext, it) },
                    sort,
                    {
                        repo.settings.saveLiveSortAsync(it)
                        repo.settings.saveBrowseChoiceAsync(choiceKey, selected, it.name)
                    },
                    Modifier.focusRequester(sortFocus).focusProperties {
                        up = actions.menuFocus()
                        left = recordingsFocus
                        right = FocusRequester.Cancel
                        down = if (watchFocus.isAttached) watchFocus.requester else firstVisibleFocus.target
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    Modifier.width(150.dp).fillMaxHeight().onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionLeft) {
                            runCatching { actions.menuFocus().requestFocus() }
                            true
                        } else {
                            false
                        }
                    }.focusProperties {
                        enter = { if (catVisible()) categoryFocus.target else FocusRequester.Default }
                        exit = { dir ->
                            when (dir) {
                                FocusDirection.Up -> searchFocus
                                FocusDirection.Left -> actions.menuFocus()
                                FocusDirection.Right -> firstVisibleFocus.target
                                else -> FocusRequester.Default
                            }
                        }
                    },
                    state = catState,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    contentPadding = PaddingValues(bottom = 32.dp),
                ) {
                    items(categories, key = { it.id }) { c ->
                        val group = c.id.startsWith(GROUP_PREFIX)
                        val special = c.id == ALL || c.id == RECENT || c.id == FAVS || group
                        CategoryItem(
                            name = c.name,
                            count = when (c.id) {
                                ALL -> visible.size
                                RECENT -> recent.size
                                FAVS -> favs.size
                                in groupItems -> groupItems[c.id]?.size
                                else -> counts[c.id]
                            },
                            selected = c.id == selected,
                            locked = !special && rules.isCategoryMarkedLocked(playlist, ContentType.LIVE, c.id),
                            onClick = {
                                if (!special && rules.isCategoryLocked(playlist, ContentType.LIVE, c.id)) {
                                    actions.requireUnlock {
                                        selected = c.id
                                        jumpToList += 1
                                        repo.settings.saveBrowseChoiceAsync(choiceKey, c.id, sort.name)
                                    }
                                } else {
                                    selected = c.id
                                    jumpToList++
                                    repo.settings.saveBrowseChoiceAsync(choiceKey, c.id, sort.name)
                                }
                            },
                            onLongClick = when {
                                group -> ({ actions.groupLongPress(c.id.removePrefix(GROUP_PREFIX), c.name) })
                                special -> null
                                else -> ({ actions.categoryLongPress(ContentType.LIVE, c.id, c.name) })
                            },
                            modifier = if (c.id == selected) categoryFocus.attach() else Modifier,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Box(Modifier.width(320.dp).fillMaxHeight()) {
                    if (items.isEmpty()) {
                        val hint = when (selected) {
                            FAVS -> uiContext.getString(R.string.ui_favorites_hint)
                            RECENT -> uiContext.getString(R.string.ui_history_empty_hint)
                            in groupItems -> uiContext.getString(R.string.ui_group_empty_hint)
                            else -> null
                        }
                        EmptyState(Icons.Rounded.Tv, uiContext.getString(R.string.ui_channels_empty), hint)
                    } else {
                        LazyColumn(
                            // Re-entering the list returns to the last focused channel, else the top visible one
                            // (not whichever row happens to be level with the category).
                            Modifier.fillMaxSize().focusProperties {
                                enter = { firstVisibleFocus.target }
                                exit = { dir ->
                                    when (dir) {
                                        FocusDirection.Left -> if (catVisible()) categoryFocus.target else FocusRequester.Default
                                        FocusDirection.Right -> watchFocus.target
                                        FocusDirection.Up -> searchFocus
                                        else -> FocusRequester.Default
                                    }
                                }
                            },
                            state = listState,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            contentPadding = PaddingValues(top = 4.dp, bottom = 48.dp, start = 4.dp, end = 4.dp),
                        ) {
                            itemsIndexed(items) { i, s ->
                                val rowFocus = remember(s.id) { FocusRequester() }
                                // Lint misses the direct ProduceStateScope.value assignment in this producer.
                                @SuppressLint("ProduceStateDoesNotAssignValue")
                                val nowProg by produceState<Programme?>(null, s.id, gen, nowSec / 60) { value = epgSvc.nowPlaying(playlist.id, s, nowSec) }
                                ChannelRow(
                                    number = i + 1,
                                    stream = s,
                                    favorite = favoriteKey(playlist, s) in actions.favorites,
                                    // First OK starts the channel in the preview; OK on the one already playing goes fullscreen.
                                    onClick = {
                                        runCatching { rowFocus.requestFocus() }
                                        focused = s
                                        lastFocusedIndex = i
                                        if (preview?.channel?.id == s.id) openFullscreen(i) else preview?.play(s) ?: openFullscreen(i)
                                    },
                                    onLongClick = { actions.longPress(s, categories.firstOrNull { it.id == s.categoryId }?.name) },
                                    onFocused = { focused = s; lastFocusedIndex = i },
                                    nowTitle = nowProg?.let { "${it.title} · ${formatClock(it.start)}–${formatClock(it.stop)}" },
                                    progress = nowProg?.let { (nowSec - it.start).toFloat() / (it.stop - it.start).coerceAtLeast(1) },
                                    modifier = Modifier
                                        .focusRequester(rowFocus)
                                        .then(if (i == restoreIndex) Modifier.focusRequester(itemFocus) else Modifier)
                                        .then(if (i == firstVisible) firstVisibleFocus.attach() else Modifier),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.width(20.dp))
                LiveNowInfo(
                    stream = focused,
                    epg = epg,
                    nowSec = nowSec,
                    preview = preview,
                    favorite = focused?.let { favoriteKey(playlist, it) in actions.favorites } == true,
                    archive = focused?.let { Catchup.available(playlist, it) } == true,
                    watchFocus = watchFocus,
                    sortFocus = sortFocus,
                    onLeftTarget = { if (firstVisibleFocus.isAttached) firstVisibleFocus.requester else if (catVisible()) categoryFocus.target else FocusRequester.Default },
                    onFullscreen = { focused?.let { f -> items.indexOfFirst { it.id == f.id }.takeIf { it >= 0 }?.let(::openFullscreen) } },
                    onFavorite = { focused?.let(actions.toggleFavorite) },
                    onMatch = { showMatch = true },
                    onPast = { showPast = true },
                    modifier = Modifier.weight(1f).fillMaxHeight().padding(bottom = 24.dp),
                )
            }
        }
    }
    if (showMatch) focused?.let { s -> EpgMatchDialog(playlist, s, onDismiss = { showMatch = false }) }
    if (showPast) focused?.let { s ->
        PastBroadcastsDialog(playlist, s, onPlay = { p ->
            Catchup.streamFor(playlist, s, p)?.let { preview?.release(); actions.open(listOf(it), 0) }
        }, onDismiss = { showPast = false })
    }
}

private fun liveSortLabel(context: android.content.Context, sort: LiveSort): String = context.getString(when (sort) {
    LiveSort.DEFAULT -> R.string.ui_sort_default
    LiveSort.NUMBER -> R.string.ui_sort_number
    LiveSort.AZ -> R.string.ui_sort_az
    LiveSort.ZA -> R.string.ui_sort_za
})

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun LiveNowInfo(
    stream: Stream?,
    epg: List<EpgEntry>,
    nowSec: Long,
    preview: LivePreview?,
    favorite: Boolean,
    archive: Boolean,
    watchFocus: SafeFocusRequester,
    sortFocus: FocusRequester,
    onLeftTarget: () -> FocusRequester,
    onFullscreen: () -> Unit,
    onFavorite: () -> Unit,
    onMatch: () -> Unit,
    onPast: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiContext = LocalContext.current
    Column(modifier, verticalArrangement = Arrangement.Bottom) {
        if (stream == null) {
            Text(uiContext.getString(R.string.ui_choose_channel), style = MaterialTheme.typography.bodyMedium, color = Palette.TextMuted)
        } else {
            val now = epg.firstOrNull()
            Text(
                "${uiContext.getString(if (now != null) R.string.ui_now else R.string.ui_live)} · ${stream.name.uppercase()}",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.5.sp,
                color = Color(0xB3F5F5F7),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                now?.title ?: stream.name,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.ExtraBold,
                color = Color(0xFFF5F5F7),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            if (now != null) {
                Text("${formatClock(now.start)}–${formatClock(now.end)}", style = MaterialTheme.typography.bodySmall, color = Palette.TextMuted)
                if (now.end > now.start) {
                    Spacer(Modifier.height(6.dp))
                    ProgressBar((nowSec - now.start).toFloat() / (now.end - now.start), Modifier.width(220.dp).height(4.dp))
                }
            } else {
                Text(uiContext.getString(R.string.ui_no_programme), style = MaterialTheme.typography.bodySmall, color = Palette.TextMuted)
            }
            epg.getOrNull(1)?.let { next ->
                Spacer(Modifier.height(8.dp))
                Text(
                    uiContext.getString(R.string.ui_next_at, formatClock(next.start), next.title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xBFF5F5F7),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val err = if (preview?.channel?.id == stream.id) preview.error else null
            if (err != null) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = Palette.Live, modifier = Modifier.size(18.dp))
                    Text(
                        "${uiContext.getString(R.string.play_no_stream)} · $err",
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Column(
                Modifier
                    .focusProperties {
                        enter = { watchFocus.target }
                        exit = { dir ->
                            when (dir) {
                                FocusDirection.Left -> onLeftTarget()
                                FocusDirection.Up -> sortFocus
                                else -> FocusRequester.Default
                            }
                        }
                    }
                    .focusGroup(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton(
                        uiContext.getString(R.string.ui_watch),
                        Icons.Rounded.PlayArrow,
                        // Not primary here: focus mostly sits in the channel list, and a white button beside it reads as focused.
                        modifier = watchFocus.attach(),
                        onClick = onFullscreen,
                    )
                    ActionButton(
                        uiContext.getString(if (favorite) R.string.ui_remove_favorites else R.string.ui_add_favorites),
                        if (favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        onClick = onFavorite,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (archive) ActionButton(uiContext.getString(R.string.ui_past), Icons.Rounded.History, onClick = onPast)
                    ActionButton(uiContext.getString(R.string.ui_epg_match), Icons.Rounded.Tune, onClick = onMatch)
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(uiContext.getString(R.string.ui_live_hint), style = MaterialTheme.typography.labelSmall, color = Palette.TextMuted)
        }
    }
}
