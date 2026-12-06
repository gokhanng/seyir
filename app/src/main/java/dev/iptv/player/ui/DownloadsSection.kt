package dev.iptv.player.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import dev.iptv.player.R
import dev.iptv.player.data.ContentType
import dev.iptv.player.data.Playlist
import dev.iptv.player.data.Repository
import dev.iptv.player.data.Stream
import dev.iptv.player.download.DlStatus
import dev.iptv.player.download.Download
import dev.iptv.player.download.DownloadDb
import dev.iptv.player.download.Downloads
import dev.iptv.player.record.RecordingMath
import dev.iptv.player.record.RecordingStorage
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun DownloadsSection(repo: Repository, playlist: Playlist, onPlay: (List<Stream>, Int) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dao = remember { DownloadDb.get(context).dao() }
    val all by remember { dao.observeAll() }.collectAsState(initial = emptyList())
    val items = remember(all, playlist.id) { all.filter { it.playlistId == playlist.id } }
    var menu by remember { mutableStateOf<Download?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val free = remember(items) { RecordingStorage.freeBytes(Downloads.dir(context)) }
    val first = remember { FocusRequester() }

    LaunchedEffect(items.isNotEmpty()) {
        if (items.isNotEmpty()) {
            withFrameNanos { }
            runCatching { first.requestFocus() }
        }
    }

    fun play(d: Download) {
        val path = d.filePath
        if (d.status != DlStatus.DONE || path == null || !File(path).isFile) {
            message = context.getString(R.string.dl_file_missing)
            return
        }
        scope.launch {
            Downloads.ensureLoaded(context)
            if (d.type == ContentType.SERIES.name && d.seriesId != null) {
                // Every downloaded episode of the show, in order, so "next episode" keeps working offline.
                val episodes = items.filter { it.status == DlStatus.DONE && it.seriesId == d.seriesId }
                    .sortedWith(compareBy({ it.season }, { it.episode }))
                onPlay(episodes.map(Downloads::streamOf), episodes.indexOfFirst { it.id == d.id }.coerceAtLeast(0))
            } else {
                onPlay(listOf(Downloads.streamOf(d)), 0)
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                ScreenTitle(context.getString(R.string.dl_section), stringResource(R.string.dl_storage, RecordingMath.formatBytes(free)))
            }
            if (items.any { it.status == DlStatus.PAUSED || it.status == DlStatus.FAILED }) {
                TvButton(
                    context.getString(R.string.dl_resume_all),
                    onClick = { scope.launch { Downloads.resumeAll(context) } },
                    icon = Icons.Rounded.Refresh,
                )
            }
        }
        val wifiOnly by remember { repo.settings.flow(dev.iptv.player.data.Setting.DownloadWifiOnly) }.collectAsState(initial = true)
        ToggleRow(context.getString(R.string.dl_wifi_only), wifiOnly, { v -> scope.launch { repo.settings.set(dev.iptv.player.data.Setting.DownloadWifiOnly, v); Downloads.kick(context) } },
            subtitle = context.getString(R.string.dl_wifi_only_hint))
        Spacer(Modifier.height(6.dp))
        Text(
            context.getString(R.string.dl_notice),
            style = MaterialTheme.typography.labelMedium,
            color = Palette.TextFaint,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.Gold, modifier = Modifier.padding(bottom = 8.dp)) }
        if (items.isEmpty()) {
            EmptyState(Icons.Rounded.Download, context.getString(R.string.dl_empty), context.getString(R.string.dl_empty_hint))
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 48.dp, start = 4.dp, end = 4.dp, top = 4.dp)) {
                itemsIndexed(items, key = { _, d -> d.id }) { i, d ->
                    DownloadRow(
                        d,
                        onClick = { if (d.status == DlStatus.DONE) play(d) else menu = d },
                        onLongClick = { menu = d },
                        modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
                    )
                }
            }
        }
    }

    menu?.let { d -> DownloadMenu(d, onPlay = { play(d) }, onDismiss = { menu = null }) }
}

/** Pause / resume / retry / delete card for one download; [onPlay] adds "Play" for a finished one. */
@Composable
fun DownloadMenu(d: Download, onPlay: (() -> Unit)?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }
    if (confirmDelete) {
        ConfirmDialog(
            title = context.getString(R.string.dl_delete),
            message = stringResource(R.string.dl_delete_confirm, d.title),
            confirmLabel = context.getString(R.string.play_delete),
            onConfirm = { onDismiss(); scope.launch { Downloads.delete(context, d) } },
            onDismiss = onDismiss,
        )
        return
    }
    val actions = buildList {
        if (d.status == DlStatus.DONE && onPlay != null) add(CardAction(context.getString(R.string.play_play), Icons.Rounded.PlayArrow) { onDismiss(); onPlay() })
        if (d.status == DlStatus.QUEUED || d.status == DlStatus.RUNNING) {
            add(CardAction(context.getString(R.string.dl_pause), Icons.Rounded.Pause) { onDismiss(); scope.launch { Downloads.pause(context, d) } })
        }
        if (d.status == DlStatus.PAUSED) add(CardAction(context.getString(R.string.dl_resume), Icons.Rounded.Download) { onDismiss(); scope.launch { Downloads.retry(context, d) } })
        if (d.status == DlStatus.FAILED) add(CardAction(context.getString(R.string.dl_retry), Icons.Rounded.Refresh) { onDismiss(); scope.launch { Downloads.retry(context, d) } })
        add(CardAction(context.getString(R.string.dl_delete), Icons.Rounded.Delete, destructive = true) { confirmDelete = true })
    }
    ActionCard(d.title, listOfNotNull(d.seriesName, downloadStatusLabel(d)).joinToString(" · "), actions, onDismiss = onDismiss)
}

@Composable
fun downloadStatusLabel(d: Download): String = when (d.status) {
    DlStatus.DONE -> stringResource(R.string.dl_done)
    DlStatus.RUNNING -> stringResource(R.string.dl_downloading, downloadPercent(d))
    DlStatus.QUEUED -> stringResource(R.string.dl_queued)
    DlStatus.PAUSED -> stringResource(R.string.dl_paused)
    else -> stringResource(R.string.dl_failed)
}

fun downloadPercent(d: Download): Int = if (d.totalBytes > 0) (d.bytes * 100 / d.totalBytes).toInt().coerceIn(0, 100) else 0

@Composable
private fun DownloadRow(d: Download, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(12.dp)
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier.fillMaxWidth().height(72.dp).pointerClick(onClick, onLongClick),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Palette.Surface,
            contentColor = Palette.Text,
            focusedContainerColor = Palette.SurfaceHigh,
            focusedContentColor = Color.White,
        ),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(2.dp, Palette.Primary), shape = shape)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.01f),
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(40.dp).height(56.dp).clip(RoundedCornerShape(6.dp)).background(Palette.SurfaceHigh)) {
                if (d.logo != null) {
                    AsyncImage(model = d.logo, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(d.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val size = when {
                    d.status == DlStatus.DONE -> RecordingMath.formatBytes(d.bytes)
                    d.totalBytes > 0 -> "${RecordingMath.formatBytes(d.bytes)} / ${RecordingMath.formatBytes(d.totalBytes)}"
                    d.bytes > 0 -> RecordingMath.formatBytes(d.bytes)
                    else -> null
                }
                val detail = listOfNotNull(d.seriesName, size, d.error?.takeIf { d.status == DlStatus.FAILED }).joinToString("  ·  ")
                if (detail.isNotEmpty()) {
                    Text(detail, style = MaterialTheme.typography.labelMedium, color = Palette.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (d.status == DlStatus.RUNNING || (d.status != DlStatus.DONE && d.totalBytes > 0)) {
                    Spacer(Modifier.height(4.dp))
                    Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Palette.Border)) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(downloadPercent(d) / 100f).background(Palette.Primary))
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            val label = downloadStatusLabel(d)
            when (d.status) {
                DlStatus.DONE -> Pill(label, color = Palette.Primary, contentColor = Palette.OnLight)
                DlStatus.RUNNING -> Pill(label, color = Palette.Gold, contentColor = Color.Black)
                DlStatus.FAILED -> Pill(label, color = Palette.Live, contentColor = Color.White)
                else -> Pill(label)
            }
            Spacer(Modifier.size(4.dp))
        }
    }
}
