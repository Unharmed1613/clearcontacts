package eu.clearcontacts.app.ui.list

import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.NameOrder
import eu.clearcontacts.app.core.SearchHit
import eu.clearcontacts.app.core.Section
import eu.clearcontacts.app.core.sections
import eu.clearcontacts.app.core.sortedByTitle
import java.util.Locale

/** Stands for the Favorites in the letter bar. */
private const val FAVORITES_LABEL = "★"

/** An entry of the letter bar and the list item it leads to, a group's header. */
data class Jump(val label: String, val itemIndex: Int)

/** The contact list: Favorites, then the others by letter. */
class ListContent(val favorites: List<Contact>, val sections: List<Section>, private val position: Map<Long, Int>) {
    val jumps: List<Jump> = buildList {
        // Each group is a header and its rows.
        var index = 0
        if (favorites.isNotEmpty()) {
            add(Jump(FAVORITES_LABEL, index))
            index += 1 + favorites.size
        }
        for (section in sections) {
            add(Jump(section.label, index))
            index += 1 + section.contacts.size
        }
    }

    /** [hits] sorted like the list, those found by name first. */
    fun sorted(hits: List<SearchHit>): List<SearchHit> =
        hits.sortedWith(compareBy({ it.foundIn != null }, { position[it.contact.id] }))
}

fun listContent(contacts: List<Contact>, sort: NameOrder, locale: Locale): ListContent {
    val sorted = contacts.sortedByTitle(sort, locale)
    return ListContent(
        favorites = sorted.filter { it.isStarred },
        sections = sections(contacts, sort, locale),
        position = sorted.withIndex().associate { (index, contact) -> contact.id to index },
    )
}

/** Which of [count] letters is at [y] in a bar of [height]; outside it, the nearest one. */
fun letterAt(y: Float, height: Float, count: Int): Int = (y / height * count).toInt().coerceIn(0, count - 1)

/** 1 if all letters fit into [height], 2 if only every second one does, and so on. */
fun letterStep(height: Float, count: Int, minLetterHeight: Float): Int {
    val fitting = (height / minLetterHeight).toInt().coerceAtLeast(1)
    return (count + fitting - 1) / fitting
}
