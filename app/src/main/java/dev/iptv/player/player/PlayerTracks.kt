package dev.iptv.player.player

import android.content.Context
import androidx.annotation.OptIn
import dev.iptv.player.R
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.util.Locale

/** One selectable row in the audio / subtitle / quality pickers. `group == null` means "Off" or "Auto". */
data class TrackOption(
    val label: String,
    val selected: Boolean,
    val group: Tracks.Group? = null,
    val index: Int = -1,
)

internal fun trackOptions(
    context: Context,
    tracks: Tracks,
    params: TrackSelectionParameters,
    type: Int,
    noneLabel: String?,
): List<TrackOption> {
    val disabled = type in params.disabledTrackTypes
    val groups = tracks.groups.filter { it.type == type }
    val out = ArrayList<TrackOption>()
    var ordinal = 0
    for (g in groups) for (i in 0 until g.length) {
        if (!g.isTrackSupported(i)) continue
        ordinal++
        val f = g.getTrackFormat(i)
        val label = when (type) {
            C.TRACK_TYPE_AUDIO -> audioLabel(context, f, ordinal)
            C.TRACK_TYPE_TEXT -> textLabel(context, f, ordinal)
            else -> videoLabel(f)
        }
        out += TrackOption(label, g.isTrackSelected(i) && !disabled, g, i)
    }
    if (type == C.TRACK_TYPE_VIDEO) {
        if (out.size < 2) return emptyList()
        val sorted = out.sortedByDescending { it.group!!.getTrackFormat(it.index).height }
        val auto = params.overrides.values.none { it.type == C.TRACK_TYPE_VIDEO }
        return listOf(TrackOption(context.getString(R.string.play_auto), auto)) + sorted.map { it.copy(selected = it.selected && !auto) }
    }
    disambiguate(out)
    if (noneLabel != null) {
        val anySelected = out.any { it.selected }
        out.add(0, TrackOption(noneLabel, !anySelected))
    }
    return out
}

internal fun ExoPlayer.selectTrack(type: Int, option: TrackOption) {
    val b = trackSelectionParameters.buildUpon()
    val group = option.group
    if (group == null) {
        if (type == C.TRACK_TYPE_TEXT) b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        else b.clearOverridesOfType(type)
    } else {
        b.setTrackTypeDisabled(type, false)
        b.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.index))
    }
    trackSelectionParameters = b.build()
}

/**
 * Two tracks with the same label ("Türkçe", "Türkçe") cannot be told apart, so duplicates get what differs:
 * SDH first, then the subtitle format, and as a last resort a running number.
 */
internal fun disambiguate(options: MutableList<TrackOption>) {
    for (round in 0..2) {
        val repeated = options.groupingBy { it.label }.eachCount().filterValues { it > 1 }.keys
        if (repeated.isEmpty()) return
        val seen = HashMap<String, Int>()
        val before = options.toList() // decide each round from the labels as they were, not half-renamed
        for ((k, o) in before.withIndex()) {
            if (o.label !in repeated) continue
            val f = o.group?.getTrackFormat(o.index) ?: continue
            val n = (seen[o.label] ?: 0) + 1
            seen[o.label] = n
            val extra = when (round) {
                0 -> if (f.roleFlags and C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND != 0) "SDH" else null
                // Only when the format actually differs; "SRT" on every copy would not help.
                1 -> textFormatLabel(f.sampleMimeType).takeIf {
                    before.filter { it.label == o.label }.map { d -> d.group?.getTrackFormat(d.index)?.sampleMimeType }.distinct().size > 1
                }
                else -> "#$n"
            } ?: continue
            options[k] = o.copy(label = "${o.label} · $extra")
        }
    }
}

private fun textFormatLabel(mime: String?) = when (mime) {
    MimeTypes.APPLICATION_SUBRIP -> "SRT"
    MimeTypes.TEXT_SSA -> "ASS"
    MimeTypes.TEXT_VTT -> "VTT"
    MimeTypes.APPLICATION_TTML -> "TTML"
    MimeTypes.APPLICATION_PGS -> "PGS"
    MimeTypes.APPLICATION_DVBSUBS -> "DVB"
    MimeTypes.APPLICATION_VOBSUB -> "VobSub"
    MimeTypes.APPLICATION_CEA608, MimeTypes.APPLICATION_CEA708 -> "CC"
    else -> null
}

private fun languageName(context: Context, code: String?): String? {
    if (code.isNullOrBlank() || code == C.LANGUAGE_UNDETERMINED) return null
    val locale = context.resources.configuration.locales[0]
    val name = Locale.forLanguageTag(code).getDisplayLanguage(locale)
    return (if (name.isBlank() || name.equals(code, true)) code.uppercase() else name)
        .replaceFirstChar { it.titlecase(locale) }
}

private fun channelsLabel(n: Int) = when (n) {
    Format.NO_VALUE, 0 -> null
    1 -> "Mono"
    2 -> "Stereo"
    6 -> "5.1"
    8 -> "7.1"
    else -> "${n}ch"
}

private fun codecLabel(mime: String?) = when {
    mime == null -> null
    mime == MimeTypes.AUDIO_AC3 -> "AC3"
    mime == MimeTypes.AUDIO_E_AC3 || mime == MimeTypes.AUDIO_E_AC3_JOC -> "E-AC3"
    mime.startsWith("audio/vnd.dts") -> "DTS"
    mime == MimeTypes.AUDIO_TRUEHD -> "TrueHD"
    mime == MimeTypes.AUDIO_AAC -> "AAC"
    mime == MimeTypes.AUDIO_MPEG -> "MP3"
    mime == MimeTypes.AUDIO_OPUS -> "Opus"
    else -> null
}

private fun audioLabel(context: Context, f: Format, ordinal: Int): String {
    val lang = languageName(context, f.language)
    val parts = listOfNotNull(lang, extraLabel(context, f, lang), channelsLabel(f.channelCount), codecLabel(f.sampleMimeType))
        .distinct()
    return if (parts.isEmpty()) context.getString(R.string.play_audio_number, ordinal) else parts.joinToString(" · ")
}

private fun textLabel(context: Context, f: Format, ordinal: Int): String {
    val forced = if (f.selectionFlags and C.SELECTION_FLAG_FORCED != 0) context.getString(R.string.play_sub_forced) else null
    val lang = languageName(context, f.language)
    val parts = listOfNotNull(lang, extraLabel(context, f, lang), forced).distinct()
    return if (parts.isEmpty()) context.getString(R.string.play_sub_number, ordinal) else parts.joinToString(" · ")
}

@OptIn(UnstableApi::class)
private fun videoLabel(f: Format): String {
    val res = if (f.height > 0) "${f.height}p" else "Video"
    val rate = if (f.bitrate > 0) " · %.1f Mbps".format(Locale.US, f.bitrate / 1_000_000.0) else ""
    return res + rate
}

/** Two-letter form of an ISO 639-1/2 code ("tur" → "tr", "eng" → "en"); null when unknown/undetermined. */
internal fun normalizeLanguage(code: String?): String? {
    val c = code?.trim()?.lowercase()?.substringBefore('-')?.substringBefore('_')
    if (c.isNullOrEmpty() || c == "und" || c == "mul" || c == "zxx") return null
    if (c.length == 2) return c
    return iso3to2[c] ?: c
}

private val iso3to2: Map<String, String> by lazy {
    buildMap {
        Locale.getISOLanguages().forEach { two -> runCatching { put(Locale(two).isO3Language, two) } }
        // Bibliographic ISO 639-2/B variants that Locale does not report.
        put("ger", "de"); put("fre", "fr"); put("dut", "nl"); put("gre", "el"); put("chi", "zh"); put("per", "fa"); put("cze", "cs"); put("rum", "ro")
    }
}

/**
 * Index (into [languages], one entry per audio track in display order) of the "original language" track,
 * using TMDB's original language. When TMDB does not know the title the stream default is kept (null):
 * guessing "the non-Turkish track" picked the English dub of a Turkish documentary on the real TV.
 * When the original language is known but not among the tracks (a Japanese film with TR + EN), the
 * first non-Turkish track is the closer choice.
 */
internal fun originalAudioPick(languages: List<String?>, originalLanguage: String?): Int? {
    val want = normalizeLanguage(originalLanguage) ?: return null
    val langs = languages.map(::normalizeLanguage)
    langs.indexOf(want).takeIf { it >= 0 }?.let { return it }
    if (want == "tr" || langs.size < 2) return null
    return langs.indexOfFirst { it != null && it != "tr" }.takeIf { it >= 0 }
}

/**
 * Index (into [tracks], (language, forced) per text track in display order) of the subtitle to show by
 * default: the first full (non-forced) track in [preferred]; a forced (signs-only) track only when it is
 * the sole match. Null when no track has that language.
 */
internal fun subtitlePick(tracks: List<Pair<String?, Boolean>>, preferred: String?): Int? {
    val want = normalizeLanguage(preferred) ?: return null
    val matches = tracks.withIndex().filter { normalizeLanguage(it.value.first) == want }
    return (matches.firstOrNull { !it.value.second } ?: matches.firstOrNull())?.index
}

internal data class SubtitleCandidate(
    val language: String?,
    val label: String?,
    val forced: Boolean,
    val sdh: Boolean,
)

private val forcedLabelRegex = Regex("""(?i)\b(forced|signs|songs|zorunlu)\b""")
private val sdhLabelRegex = Regex("""(?i)\b(sdh|cc|hi)\b""")

internal fun isForcedSubtitle(selectionFlags: Int, label: String?): Boolean =
    (selectionFlags and C.SELECTION_FLAG_FORCED != 0) || (label != null && forcedLabelRegex.containsMatchIn(label))

internal fun isSdhSubtitle(roleFlags: Int, label: String?): Boolean =
    (roleFlags and C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND != 0) || (label != null && sdhLabelRegex.containsMatchIn(label))

/** Resolves a track's ISO 639-1 language from its metadata code, falling back to recognizable track labels. */
internal fun inferTrackLanguage(code: String?, label: String?): String? {
    normalizeLanguage(code)?.let { return it }
    val l = label?.trim()?.lowercase(Locale.ROOT)?.replace("\u0307", "")?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        "türk" in l || "turk" in l -> "tr"
        "engl" in l || "ingil" in l -> "en"
        "deut" in l || "germ" in l || "alman" in l -> "de"
        "fran" in l || "fren" in l -> "fr"
        "arab" in l || "arap" in l -> "ar"
        "russ" in l || "rus" in l -> "ru"
        "span" in l || "espa" in l || "ispanyol" in l -> "es"
        "ital" in l -> "it"
        else -> null
    }
}

/**
 * Deterministic subtitle picker: matches by code or label fallback and prioritizes
 * clean full tracks > SDH full tracks > forced tracks (never flipping randomly between tracks).
 */
internal fun subtitlePickDetailed(tracks: List<SubtitleCandidate>, preferred: String?): Int? {
    val want = normalizeLanguage(preferred) ?: return null
    val matches = tracks.withIndex().filter { inferTrackLanguage(it.value.language, it.value.label) == want }
    if (matches.isEmpty()) return null
    return (matches.firstOrNull { !it.value.forced && !it.value.sdh }
        ?: matches.firstOrNull { !it.value.forced }
        ?: matches.first()).index
}

/** Setting value to persist for [Setting.PreferredSubtitleLanguage] when the user picks [option] in the player. */
internal fun subtitleSettingForOption(option: TrackOption): String? {
    val group = option.group ?: return ""
    val f = group.getTrackFormat(option.index)
    return inferTrackLanguage(f.language, f.label)
}

/** The track's own label unless it just repeats the language ("Türkçe · TÜRKÇE", "Turkish"). */
private fun extraLabel(context: Context, f: Format, languageName: String?): String? {
    val label = f.label?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val locale = context.resources.configuration.locales[0]
    val repeats = label.equals(f.language, true) ||
        (languageName != null && label.lowercase(locale) == languageName.lowercase(locale)) ||
        (f.language != null && label.equals(Locale.forLanguageTag(f.language!!).getDisplayLanguage(Locale.ENGLISH), true))
    return label.takeUnless { repeats }
}
