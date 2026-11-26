package dev.privateassistant.app.data

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * The launcher activities of the user this app runs as, from Android's LauncherApps. It is user-aware:
 * on the test tablet the app runs in user 10, and only that user's apps (and package events) count.
 */
class AndroidLauncherApps(context: Context) : LauncherAppSource {
    private val context = context.applicationContext ?: context
    private val launcherApps: LauncherApps? = this.context.getSystemService(LauncherApps::class.java)
    private val user: UserHandle = Process.myUserHandle()

    /** The last LauncherActivityInfo seen per app key, for its icon. */
    private val infos = ConcurrentHashMap<String, LauncherActivityInfo>()

    override fun all(): List<LauncherApp> {
        val list = launcherApps?.getActivityList(null, user).orEmpty()
        infos.clear()
        return list.map(::keep)
    }

    override fun of(packageName: String): List<LauncherApp> {
        infos.keys.removeAll { it.startsWith("$packageName/") }
        return launcherApps?.getActivityList(packageName, user).orEmpty().map(::keep)
    }

    private fun keep(info: LauncherActivityInfo): LauncherApp {
        val component = info.componentName
        val label = runCatching { info.label?.toString() }.getOrNull()?.takeIf { it.isNotBlank() } ?: component.packageName
        return LauncherApp(label, component.packageName, component.className).also { infos[it.key] = info }
    }

    /** The app's launcher icon at [densityDpi]; before the first read (a cold start from the cache) from the package manager. */
    fun icon(app: LauncherApp, densityDpi: Int): Drawable? =
        runCatching { infos[app.key]?.getIcon(densityDpi) }.getOrNull()
            ?: runCatching { context.packageManager.getActivityIcon(ComponentName(app.packageName, app.activity)) }.getOrNull()

    override fun watch(onChange: (PackageChange) -> Unit): AutoCloseable {
        val apps = launcherApps ?: return AutoCloseable {}
        val callback = object : LauncherApps.Callback() {
            private fun mine(user: UserHandle) = user == this@AndroidLauncherApps.user

            override fun onPackageAdded(packageName: String, user: UserHandle) {
                if (mine(user)) onChange(PackageChange.Added(packageName))
            }

            override fun onPackageRemoved(packageName: String, user: UserHandle) {
                if (mine(user)) onChange(PackageChange.Removed(packageName))
            }

            override fun onPackageChanged(packageName: String, user: UserHandle) {
                if (mine(user)) onChange(PackageChange.Changed(packageName))
            }

            // Apps on storage that came or went: read each again (gone ones then have no activities).
            override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) {
                if (mine(user)) packageNames.forEach { onChange(PackageChange.Changed(it)) }
            }

            override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) {
                if (mine(user)) packageNames.forEach { onChange(PackageChange.Changed(it)) }
            }
        }
        apps.registerCallback(callback, Handler(Looper.getMainLooper()))
        return AutoCloseable { apps.unregisterCallback(callback) }
    }
}

/**
 * App icons as bitmaps, decoded off the main thread at [sizePx] and kept in memory, so the Apps page
 * draws them at once. A package that changes is forgotten and decoded again; [version] says when.
 */
class AppIcons(private val sizePx: Int, private val load: (LauncherApp) -> Drawable?) {
    private val memory = object : LruCache<String, ImageBitmap>(MAX_KB) {
        override fun sizeOf(key: String, value: ImageBitmap) = maxOf(1, value.width * value.height * 4 / 1024)
    }

    private val _version = MutableStateFlow(0)
    /** Goes up each time icons are forgotten, so what shows them reads them again. */
    val version: StateFlow<Int> = _version.asStateFlow()

    fun cached(key: String): ImageBitmap? = memory.get(key)

    /** The icon, from memory or decoded on a background thread; null if the app has none to give. */
    suspend fun get(app: LauncherApp): ImageBitmap? = memory.get(app.key) ?: withContext(Dispatchers.Default) { decode(app) }

    /** Decodes the icons not yet in memory, in order: the page then opens with them in place. */
    suspend fun warm(apps: List<LauncherApp>) = withContext(Dispatchers.Default) {
        for (app in apps) {
            ensureActive()
            if (memory.get(app.key) == null) decode(app)
        }
    }

    fun forget(packageName: String) {
        memory.snapshot().keys.filter { it.startsWith("$packageName/") }.forEach { memory.remove(it) }
        _version.value++
    }

    private fun decode(app: LauncherApp): ImageBitmap? =
        runCatching { load(app)?.toBitmap(sizePx, sizePx)?.asImageBitmap() }.getOrNull()?.also { memory.put(app.key, it) }

    private companion object {
        /** About 150 icons at the tablet's size; far more than a kitchen tablet has. */
        const val MAX_KB = 24 * 1024
    }
}
