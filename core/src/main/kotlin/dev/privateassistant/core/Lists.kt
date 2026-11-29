package dev.privateassistant.core

import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.i18n.Words
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale

@Serializable
data class ListItem(val id: Int, val text: String)

/**
 * The shopping list and the to-do list, kept on the tablet in [store].
 * Items are stored as said ("milk"); [display] capitalises them for the screen.
 */
class ListBook(private val store: TextStore? = null) {
    @Serializable
    private data class Saved(val nextId: Int = 1, val lists: Map<String, List<ListItem>> = emptyMap())

    private val _lists = MutableStateFlow<Map<String, List<ListItem>>>(emptyMap())
    private var nextId = 1

    /** List key ([SHOPPING], [TODO]) → items, oldest first. */
    val lists: StateFlow<Map<String, List<ListItem>>> = _lists.asStateFlow()

    init {
        runCatching { store?.read()?.let { json.decodeFromString(Saved.serializer(), it) } }.getOrNull()?.let {
            nextId = it.nextId
            _lists.value = it.lists
        }
    }

    fun items(list: String): List<ListItem> = _lists.value[list].orEmpty()

    /** Adds what is not there yet. Returns (added, already there). */
    @Synchronized
    fun add(list: String, texts: List<String>): Pair<List<String>, List<String>> {
        val current = items(list).toMutableList()
        val added = ArrayList<String>()
        val already = ArrayList<String>()
        for (raw in texts) {
            val text = raw.trim().trimEnd('.', ',').trim()
            if (text.isEmpty()) continue
            if (current.any { same(it.text, text) }) already += text
            else {
                current += ListItem(nextId++, text)
                added += text
            }
        }
        if (added.isNotEmpty()) put(list, current)
        return added to already
    }

    /** Removes items matching [texts]. Returns (removed, not found). */
    @Synchronized
    fun remove(list: String, texts: List<String>): Pair<List<String>, List<String>> {
        var current = items(list)
        val removed = ArrayList<String>()
        val missing = ArrayList<String>()
        for (text in texts) {
            val hit = current.firstOrNull { same(it.text, text) }
            if (hit == null) missing += text.trim()
            else {
                current = current - hit
                removed += hit.text
            }
        }
        if (removed.isNotEmpty()) put(list, current)
        return removed to missing
    }

    /** Ticks one item off; returns it and where it was, so it can be put back. */
    @Synchronized
    fun removeId(list: String, id: Int): Pair<ListItem, Int>? {
        val current = items(list)
        val index = current.indexOfFirst { it.id == id }
        if (index < 0) return null
        put(list, current - current[index])
        return current[index] to index
    }

    /** Undo for [removeId]. */
    @Synchronized
    fun restore(list: String, item: ListItem, index: Int) {
        val current = items(list).toMutableList()
        if (current.any { it.id == item.id }) return
        current.add(index.coerceIn(0, current.size), item)
        put(list, current)
    }

    @Synchronized
    fun clear(list: String): Int {
        val n = items(list).size
        if (n > 0) put(list, emptyList())
        return n
    }

    private fun put(list: String, items: List<ListItem>) {
        _lists.value = _lists.value + (list to items)
        val s = store ?: return
        runCatching { s.write(json.encodeToString(Saved.serializer(), Saved(nextId, _lists.value))) }
    }

    companion object {
        const val SHOPPING = "shopping"
        const val TODO = "todo"
        private val json = Json { ignoreUnknownKeys = true }

        /** The words of the language pack's `values.json` `slots` table ([Words]): list names, joins, articles, plurals. */
        private val slots get() = Words.current.values.slots

        /** "to-do", "todo list", "tasks" → [TODO] (the pack's `todo_lists`); anything else is the shopping list. */
        fun listKey(name: String?): String {
            val n = name?.let(Text::fold)?.replace(Regex("[^\\p{L}]"), "") ?: return SHOPPING
            return if (slots.todoLists.any { n.startsWith(it) }) TODO else SHOPPING
        }

        fun spokenName(list: String): String = if (list == TODO) Say.ShoppingLists.todo() else Say.ShoppingLists.shopping()

        /**
         * Splits "eggs, bread and milk" into separate items for the shopping list. A to-do item
         * ("call the plumber and the electrician") is kept whole.
         */
        fun splitItems(text: String, list: String): List<String> {
            val parts = if (list == TODO) listOf(text) else text.split(Regex(",|;|\\b(?:${Words.alternatives(slots.itemJoins)})\\b|&"))
            return parts.map { clean(it) }.filter { it.isNotEmpty() }
        }

        /** Single spaces, and one of the pack's `item_articles` dropped from the start. */
        private fun clean(s: String): String =
            s.trim().replace(Regex("\\s+"), " ").replace(Regex("^(?:${Words.alternatives(slots.itemArticles)})\\s+", RegexOption.IGNORE_CASE), "").trim()

        /** Same item, ignoring case, articles and a plural (the pack's `item_plurals`): "Eggs" matches "an egg". */
        fun same(a: String, b: String): Boolean = key(a) == key(b)

        private fun key(s: String): String {
            val plurals = slots.itemPluralRules
            return clean(Text.fold(s)).replace(Regex("[^\\p{L}0-9 ]"), "").split(' ').filter { it.isNotEmpty() }
                .joinToString(" ") { w -> plurals.firstOrNull { (pattern, _) -> pattern.matches(w) }?.let { (pattern, to) -> pattern.replace(w, to) } ?: w }
        }

        fun display(text: String): String = text.replaceFirstChar { it.titlecase(Locale.ROOT) }
    }
}
