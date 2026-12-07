package ru.lazytv

/**
 * The rows of the source picker. The screens keep the clicks and the dialog; the order of the rows and their captions
 * are built here, so the card and the player show the same list and it can be checked without an activity.
 */
internal sealed class SourceRow {
    /** "‹ Назад" of the expanded "other years" list. */
    object Back : SourceRow()

    /** A release of the film. */
    data class Release(val variant: Variant) : SourceRow()

    /** "Другие годы и части (N)" of the main list. */
    data class OtherYears(val hidden: Int) : SourceRow()

    /** "Торренты (TorrServe)" of the main list. */
    object Torrents : SourceRow()
}

/** A row with the caption the picker shows for it. */
internal class SourceItem(val row: SourceRow, val label: String)

/** "Source, title, note": the title is left out when it just repeats the film itself. */
internal fun sourceLabel(v: Variant, name: String, separator: String = ", "): String = buildString {
    append(v.source)
    if (v.title.isNotEmpty() && !v.title.equals(name, ignoreCase = true)) {
        append(separator)
        append(v.title)
    }
    if (v.note.isNotEmpty()) {
        append(separator)
        append(v.note)
    }
}

/**
 * The rows in the order they are shown with their captions: the releases of the year, then "other years" and the
 * torrents of the main list. [separator] and [mark] keep the two pickers apart: the card writes "Source, title", the
 * player writes "Source • title" and puts [mark] before the row [current] calls playing.
 */
internal fun sourceItems(
    variants: List<Variant>,
    year: String,
    tv: Boolean,
    allYears: Boolean,
    name: String,
    originalTitle: String,
    separator: String = ", ",
    mark: String = "",
    current: (SourceRow) -> Boolean = { false },
): List<SourceItem> {
    val (shown, hidden) = Sources.forYear(variants, year, tv, allYears, listOf(name, originalTitle))
    val items = mutableListOf<SourceItem>()
    fun add(row: SourceRow, caption: String) {
        val prefix = if (mark.isNotEmpty() && current(row)) mark + " " else ""
        items.add(SourceItem(row, prefix + caption))
    }
    if (allYears) add(SourceRow.Back, "‹ Назад")
    shown.forEach { add(SourceRow.Release(it), sourceLabel(it, name, separator)) }
    if (hidden > 0) add(SourceRow.OtherYears(hidden), "Другие годы и части ($hidden)")
    // the torrents belong to the main list only, not to the expanded "other years" one
    if (!allYears) add(SourceRow.Torrents, "Торренты (TorrServe)")
    return items
}
