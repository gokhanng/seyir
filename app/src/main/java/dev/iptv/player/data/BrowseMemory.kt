package dev.iptv.player.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class BrowseChoice(val category: String = "", val sort: String = "")

private val browseJson = Json { ignoreUnknownKeys = true }
private val browseSaveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val browseMutex = Mutex()
@Volatile private var cachedBrowsePrefs: String? = null
@Volatile private var cachedVodSortValue: VodSort? = null
@Volatile private var cachedLiveSortValue: LiveSort? = null

internal fun browseKey(profileId: String, playlistId: String, type: ContentType): String =
    "$profileId|$playlistId|${type.name}"

internal fun decodeBrowsePrefs(raw: String): Map<String, BrowseChoice> =
    if (raw.isBlank()) emptyMap()
    else runCatching { browseJson.decodeFromString<Map<String, BrowseChoice>>(raw) }.getOrDefault(emptyMap())

internal fun updateBrowsePref(raw: String, key: String, category: String, sort: String): String {
    val map = decodeBrowsePrefs(raw).toMutableMap()
    map[key] = BrowseChoice(category = category, sort = sort)
    if (key.endsWith("|MOVIE") || key.endsWith("|SERIES")) {
        val prefix = key.substringBeforeLast('|')
        for (vodType in listOf("MOVIE", "SERIES")) {
            val sibling = "$prefix|$vodType"
            if (sibling != key) {
                val prev = map[sibling] ?: BrowseChoice()
                map[sibling] = prev.copy(sort = sort)
            }
        }
        map["${key.substringBefore('|')}|VOD_SORT"] = BrowseChoice(sort = sort)
    }
    return browseJson.encodeToString(map)
}

fun cachedVodSort(): VodSort? = cachedVodSortValue
fun cachedLiveSort(): LiveSort? = cachedLiveSortValue

fun cachedBrowseChoice(key: String): BrowseChoice? {
    val raw = cachedBrowsePrefs ?: return null
    val entry = decodeBrowsePrefs(raw)[key] ?: BrowseChoice()
    return when {
        key.endsWith("|MOVIE") || key.endsWith("|SERIES") -> entry.copy(sort = cachedVodSortValue?.name ?: entry.sort)
        key.endsWith("|LIVE") -> entry.copy(sort = cachedLiveSortValue?.name ?: entry.sort)
        else -> entry
    }
}

suspend fun SettingsStore.vodSortOrder(): VodSort {
    val stored = get(Setting.VodSortOrder)
    val resolved = VodSort.entries.firstOrNull { it.name == stored } ?: VodSort.DEFAULT
    cachedVodSortValue = resolved
    return resolved
}

fun SettingsStore.saveVodSortAsync(sort: VodSort) {
    cachedVodSortValue = sort
    browseSaveScope.launch {
        browseMutex.withLock {
            set(Setting.VodSortOrder, sort.name)
        }
    }
}

suspend fun SettingsStore.liveSortOrder(): LiveSort {
    val stored = get(Setting.LiveSortOrder)
    val resolved = LiveSort.entries.firstOrNull { it.name == stored } ?: LiveSort.DEFAULT
    cachedLiveSortValue = resolved
    return resolved
}

fun SettingsStore.saveLiveSortAsync(sort: LiveSort) {
    cachedLiveSortValue = sort
    browseSaveScope.launch {
        browseMutex.withLock {
            set(Setting.LiveSortOrder, sort.name)
        }
    }
}

suspend fun SettingsStore.browseChoice(key: String): BrowseChoice {
    val raw = browseMutex.withLock {
        cachedBrowsePrefs ?: get(Setting.BrowsePrefs).also { cachedBrowsePrefs = it }
    }
    val map = decodeBrowsePrefs(raw)
    val entry = map[key] ?: BrowseChoice()
    return when {
        key.endsWith("|MOVIE") || key.endsWith("|SERIES") -> {
            val globalSort = vodSortOrder()
            // Migrate legacy per-section sort into the dedicated VodSortOrder setting once if needed.
            val effective = if (globalSort != VodSort.DEFAULT) globalSort else {
                val legacy = entry.sort.ifEmpty { map["${key.substringBefore('|')}|VOD_SORT"]?.sort.orEmpty() }
                (VodSort.entries.firstOrNull { it.name == legacy } ?: VodSort.DEFAULT).also {
                    if (it != VodSort.DEFAULT) saveVodSortAsync(it)
                }
            }
            entry.copy(sort = effective.name)
        }
        key.endsWith("|LIVE") -> {
            val globalSort = liveSortOrder()
            val effective = if (globalSort != LiveSort.DEFAULT) globalSort else {
                (LiveSort.entries.firstOrNull { it.name == entry.sort } ?: LiveSort.DEFAULT).also {
                    if (it != LiveSort.DEFAULT) saveLiveSortAsync(it)
                }
            }
            entry.copy(sort = effective.name)
        }
        else -> entry
    }
}

suspend fun SettingsStore.saveBrowseChoice(key: String, category: String, sort: String) {
    browseMutex.withLock {
        val base = cachedBrowsePrefs ?: get(Setting.BrowsePrefs)
        val next = updateBrowsePref(base, key, category, sort)
        cachedBrowsePrefs = next
        set(Setting.BrowsePrefs, next)
    }
}

fun SettingsStore.saveBrowseChoiceAsync(key: String, category: String, sort: String) {
    val current = cachedBrowsePrefs
    if (current != null) {
        cachedBrowsePrefs = updateBrowsePref(current, key, category, sort)
    }
    browseSaveScope.launch { saveBrowseChoice(key, category, sort) }
}
