package dev.privateassistant.app.data

import dev.privateassistant.app.ui.Favourites
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** One launcher entry: an app's name and the activity that opens it. Icons are read separately (AppIcons). */
data class LauncherApp(val label: String, val packageName: String, val activity: String) {
    val key: String get() = Favourites.key(packageName, activity)
}

/** What Android said changed. Added and Changed both mean "read that package again". */
sealed interface PackageChange {
    data class Added(val packageName: String) : PackageChange
    data class Removed(val packageName: String) : PackageChange
    data class Changed(val packageName: String) : PackageChange
    /** Read the whole list again: many packages at once (e.g. apps on removable storage), or asked for. */
    data object Everything : PackageChange
}

/** Where the list comes from: Android's LauncherApps for this user (AndroidLauncherApps), or a fake in tests. */
interface LauncherAppSource {
    /** Every launcher activity of this user. Blocking: called off the main thread. */
    fun all(): List<LauncherApp>

    /** The launcher activities of one package; empty once it is gone or has none. Blocking. */
    fun of(packageName: String): List<LauncherApp>

    /** Calls [onChange] as packages are installed, removed or changed, until closed. */
    fun watch(onChange: (PackageChange) -> Unit): AutoCloseable
}

/**
 * The apps the Apps page shows, read once when the app starts and then kept in memory, changed as
 * packages come and go, so opening the page never waits for Android. A copy of the names (no icons)
 * is kept in [cache], so even right after a restart the page has its tiles at once; the system's
 * list replaces it moments later.
 *
 * [apps] is null only before the first read on a first start (or after a damaged cache).
 * [onPackageChanged] hears each package that was added, changed or removed, so its icons are read again.
 */
class LauncherAppList(
    private val source: LauncherAppSource,
    private val cache: AppListCache,
    private val ownPackage: String,
    private val scope: CoroutineScope,
    private val background: CoroutineDispatcher = Dispatchers.IO,
    private val onPackageChanged: (String) -> Unit = {},
) {
    private val _apps = MutableStateFlow(cache.load()?.let(::tidy))
    val apps: StateFlow<List<LauncherApp>?> = _apps.asStateFlow()

    /** Applied one at a time, in the order they came, so a change during the first read is not lost. */
    private val changes = Channel<PackageChange>(Channel.UNLIMITED)
    private var watching: AutoCloseable? = null

    /** Starts watching for package changes and reads the whole list in the background. Once. */
    fun start() {
        if (watching != null) return
        watching = runCatching { source.watch { changes.trySend(it) } }
            .onFailure { log("No package callback: ${it.javaClass.simpleName}") }
            .getOrNull() ?: AutoCloseable {}
        changes.trySend(PackageChange.Everything)
        scope.launch(background) {
            for (change in changes) apply(change)
        }
    }

    /** Reads the whole list again in the background. */
    fun refresh() {
        changes.trySend(PackageChange.Everything)
    }

    private fun apply(change: PackageChange) {
        val current = _apps.value
        val next = try {
            when (change) {
                PackageChange.Everything -> source.all()
                is PackageChange.Removed -> current?.filter { it.packageName != change.packageName } ?: source.all()
                is PackageChange.Added -> reread(current, change.packageName)
                is PackageChange.Changed -> reread(current, change.packageName)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Could not read the apps: ${e.javaClass.simpleName}")
            return
        }
        val tidy = tidy(next)
        if (change != PackageChange.Everything) packageOf(change)?.takeIf { it != ownPackage }?.let(onPackageChanged)
        if (tidy == current) return
        _apps.value = tidy
        cache.save(tidy)
    }

    private fun reread(current: List<LauncherApp>?, packageName: String): List<LauncherApp> =
        if (current == null) source.all() else current.filter { it.packageName != packageName } + source.of(packageName)

    private fun packageOf(change: PackageChange) = when (change) {
        is PackageChange.Added -> change.packageName
        is PackageChange.Removed -> change.packageName
        is PackageChange.Changed -> change.packageName
        PackageChange.Everything -> null
    }

    /** Without this launcher itself, each activity once, alphabetical. */
    private fun tidy(list: List<LauncherApp>): List<LauncherApp> =
        list.filter { it.packageName != ownPackage }
            .distinctBy { it.key }
            .sortedWith(compareBy<LauncherApp>({ it.label.lowercase() }, { it.key }))

    private fun log(message: String) {
        runCatching { android.util.Log.w("Apps", message) }
    }
}

/**
 * The names and components of the launcher's apps in one small JSON file, for the first moments after a
 * restart. Never icons: those are read again from Android. A damaged file is the same as none.
 */
class AppListCache(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): List<LauncherApp>? = try {
        if (!file.isFile) null
        else json.decodeFromString(SavedAppList.serializer(), file.readText(Charsets.UTF_8)).apps.map { it.toApp() }
    } catch (e: Exception) {
        null
    }

    /** A failed write only means the next cold start reads Android's list before showing tiles. */
    fun save(apps: List<LauncherApp>) {
        val saved = SavedAppList(apps.map { SavedApp(it.label, it.packageName, it.activity) })
        runCatching { DurableFiles.write(file, json.encodeToString(SavedAppList.serializer(), saved).toByteArray(Charsets.UTF_8), keepBackup = false) }
    }
}

@Serializable
private data class SavedAppList(val apps: List<SavedApp>)

@Serializable
private data class SavedApp(val label: String, val packageName: String, val activity: String) {
    fun toApp() = LauncherApp(label, packageName, activity)
}
