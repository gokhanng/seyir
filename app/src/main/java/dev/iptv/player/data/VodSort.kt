package dev.iptv.player.data

import java.text.Collator
import java.util.Locale

/** Sort modes of the Movies / Series screens, in the order the remote cycles through them. */
enum class VodSort(val label: String) {
    DEFAULT("Varsayılan"),
    RECENT("Son eklenen"),
    RATING("Puan"),
    AZ("A-Z"),
    ZA("Z-A"),
    YEAR("Yıl"),
}

private val collator: Collator = Collator.getInstance(Locale("tr", "TR"))

fun sortStreams(items: List<Stream>, sort: VodSort): List<Stream> = when (sort) {
    VodSort.DEFAULT -> items
    VodSort.RECENT -> latestOf(items, Int.MAX_VALUE)
    VodSort.RATING -> items
        .map { it to (it.rating?.toDoubleOrNull() ?: -1.0) }
        .sortedByDescending { it.second }
        .map { it.first }
    VodSort.AZ -> items.sortedWith { a, b -> collator.compare(a.name, b.name) }
    VodSort.ZA -> items.sortedWith { a, b -> collator.compare(b.name, a.name) }
    VodSort.YEAR -> items
        .map { it to (it.year?.take(4)?.toIntOrNull() ?: -1) }
        .sortedByDescending { it.second }
        .map { it.first }
}

/**
 * Newest first by the panel's `added` timestamp (breaking ties by numeric panel id descending).
 * When timestamps are missing, numeric Xtream IDs sort newest-first; non-numeric M3U lists keep their order.
 */
fun latestOf(items: List<Stream>, limit: Int): List<Stream> {
    val sorted = when {
        items.any { (it.added ?: 0L) > 0L } -> items
            .map { Triple(it, it.added?.takeIf { a -> a > 0L } ?: Long.MIN_VALUE, it.id.toLongOrNull() ?: Long.MIN_VALUE) }
            .sortedWith(compareByDescending<Triple<Stream, Long, Long>> { it.second }.thenByDescending { it.third })
            .map { it.first }
        items.any { it.id.toLongOrNull() != null } -> items
            .map { it to (it.id.toLongOrNull() ?: Long.MIN_VALUE) }
            .sortedByDescending { it.second }
            .map { it.first }
        else -> items
    }
    return sorted.take(limit)
}

/** Individual genres across the items, most frequent first. */
fun genresOf(items: List<Stream>): List<String> =
    items.flatMap { splitGenres(it.genre) }.groupingBy { it }.eachCount().entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .map { it.key }

fun splitGenres(genre: String?): List<String> =
    genre?.split(',', '/', '|')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

fun filterByGenre(items: List<Stream>, genre: String?): List<Stream> =
    if (genre == null) items else items.filter { s -> splitGenres(s.genre).any { it.equals(genre, ignoreCase = true) } }
