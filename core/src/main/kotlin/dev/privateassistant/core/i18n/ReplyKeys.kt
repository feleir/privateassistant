package dev.privateassistant.core.i18n

/**
 * A reply's key in `replies.properties` and the names of its placeholders, in the order its typed call passes them.
 * The keys are declared in [Say]; `RepliesTest` checks each against English's file.
 */
sealed class ReplyKey(val id: String, val params: List<String>) {
    protected fun say(replies: Replies, vararg values: Any?): String = replies.format(id, params.zip(values).toMap())

    override fun toString(): String = id
}

/** A reply without placeholders. Calling it says it in [Replies.current]. */
class Reply0 internal constructor(id: String) : ReplyKey(id, emptyList()) {
    operator fun invoke(): String = format(Replies.current)
    fun format(replies: Replies): String = say(replies)
}

class Reply1<A> internal constructor(id: String, a: String) : ReplyKey(id, listOf(a)) {
    operator fun invoke(a: A): String = format(Replies.current, a)
    fun format(replies: Replies, a: A): String = say(replies, a)
}

class Reply2<A, B> internal constructor(id: String, a: String, b: String) : ReplyKey(id, listOf(a, b)) {
    operator fun invoke(a: A, b: B): String = format(Replies.current, a, b)
    fun format(replies: Replies, a: A, b: B): String = say(replies, a, b)
}

class Reply3<A, B, C> internal constructor(id: String, a: String, b: String, c: String) : ReplyKey(id, listOf(a, b, c)) {
    operator fun invoke(a: A, b: B, c: C): String = format(Replies.current, a, b, c)
    fun format(replies: Replies, a: A, b: B, c: C): String = say(replies, a, b, c)
}

class Reply4<A, B, C, D> internal constructor(id: String, a: String, b: String, c: String, d: String) : ReplyKey(id, listOf(a, b, c, d)) {
    operator fun invoke(a: A, b: B, c: C, d: D): String = format(Replies.current, a, b, c, d)
    fun format(replies: Replies, a: A, b: B, c: C, d: D): String = say(replies, a, b, c, d)
}

class Reply5<A, B, C, D, E> internal constructor(id: String, a: String, b: String, c: String, d: String, e: String) :
    ReplyKey(id, listOf(a, b, c, d, e)) {
    operator fun invoke(a: A, b: B, c: C, d: D, e: E): String = format(Replies.current, a, b, c, d, e)
    fun format(replies: Replies, a: A, b: B, c: C, d: D, e: E): String = say(replies, a, b, c, d, e)
}

/**
 * Replies keyed by data, `<prefix>.<entry>`: the kitchen tables' sentences, one per food (`kitchen.cooking.egg.soft`).
 * Every reply of a family may use any of [params], and an entry may have no reply ([orNull]): the table's "nothing
 * known". `LanguagePackTest` makes every pack have the same entries.
 */
class ReplyFamily internal constructor(val prefix: String, val params: List<String>) {
    /** Whether [entry] has a reply. */
    fun has(entry: String): Boolean = Replies.current.has(key(entry))

    /** [entry]'s reply; throws when it has none. */
    operator fun invoke(entry: String, vararg args: Pair<String, Any?>): String = Replies.current.format(key(entry), checked(args))

    /** [entry]'s reply, or null when it has none. */
    fun orNull(entry: String, vararg args: Pair<String, Any?>): String? = Replies.current.formatOrNull(key(entry), checked(args))

    fun key(entry: String): String = "$prefix.$entry"

    private fun checked(args: Array<out Pair<String, Any?>>): Map<String, Any?> {
        for ((name, _) in args) require(name in params) { "$prefix does not declare {$name}" }
        return args.toMap()
    }
}

/** A group of replies under one prefix (`lights`, `timer`), as [Say] declares them. */
abstract class ReplyGroup(val prefix: String) {
    private val declared = ArrayList<ReplyKey>()
    private val declaredFamilies = ArrayList<ReplyFamily>()

    val keys: List<ReplyKey> get() = declared
    val families: List<ReplyFamily> get() = declaredFamilies

    private fun <K : ReplyKey> add(key: K): K = key.also { declared += it }

    protected fun key(name: String): Reply0 = add(Reply0("$prefix.$name"))
    protected fun <A> key(name: String, a: String): Reply1<A> = add(Reply1("$prefix.$name", a))
    protected fun <A, B> key(name: String, a: String, b: String): Reply2<A, B> = add(Reply2("$prefix.$name", a, b))
    protected fun <A, B, C> key(name: String, a: String, b: String, c: String): Reply3<A, B, C> = add(Reply3("$prefix.$name", a, b, c))
    protected fun <A, B, C, D> key(name: String, a: String, b: String, c: String, d: String): Reply4<A, B, C, D> =
        add(Reply4("$prefix.$name", a, b, c, d))
    protected fun <A, B, C, D, E> key(name: String, a: String, b: String, c: String, d: String, e: String): Reply5<A, B, C, D, E> =
        add(Reply5("$prefix.$name", a, b, c, d, e))

    protected fun family(name: String, vararg params: String): ReplyFamily =
        ReplyFamily("$prefix.$name", params.toList()).also { declaredFamilies += it }
}
