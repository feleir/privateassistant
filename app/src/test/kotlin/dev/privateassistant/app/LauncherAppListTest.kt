package dev.privateassistant.app

import dev.privateassistant.app.data.AppListCache
import dev.privateassistant.app.data.LauncherApp
import dev.privateassistant.app.data.LauncherAppList
import dev.privateassistant.app.data.LauncherAppSource
import dev.privateassistant.app.data.PackageChange
import dev.privateassistant.app.ui.AppsLoading
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The launcher's list of apps: read once at start, kept in memory, changed as packages are installed,
 * removed or updated, and kept on disk so a cold start shows the page at once instead of "Loading…".
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LauncherAppListTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeSource(vararg apps: LauncherApp) : LauncherAppSource {
        val installed = apps.toMutableList()
        var fullQueries = 0
        var listener: ((PackageChange) -> Unit)? = null

        override fun all(): List<LauncherApp> {
            fullQueries++
            return installed.toList()
        }

        override fun of(packageName: String) = installed.filter { it.packageName == packageName }

        override fun watch(onChange: (PackageChange) -> Unit): AutoCloseable {
            listener = onChange
            return AutoCloseable { listener = null }
        }

        fun send(change: PackageChange) = listener!!.invoke(change)
    }

    private fun app(label: String, pkg: String = "com.example." + label.lowercase(), activity: String = "$pkg.Main") = LauncherApp(label, pkg, activity)

    private val netflix = app("Netflix")
    private val youtube = app("YouTube")
    private val chrome = app("chrome")
    private val self = app("Assistant", pkg = OWN)

    private fun cacheFile() = File(tmp.root, "launcher-apps.json")

    private fun TestScope.list(source: FakeSource, changed: (String) -> Unit = {}) =
        LauncherAppList(source, AppListCache(cacheFile()), OWN, backgroundScope, StandardTestDispatcher(testScheduler), onPackageChanged = changed)

    private fun labels(list: LauncherAppList) = list.apps.value?.map { it.label }

    @Test
    fun theListIsReadOnceAtStartSortedAndWithoutThisApp() = runTest {
        val source = FakeSource(youtube, self, netflix, chrome)
        val list = list(source)
        list.start()
        runCurrent()
        assertEquals(listOf("chrome", "Netflix", "YouTube"), labels(list))
        assertEquals(1, source.fullQueries)
        // Opening the page again reads what is in memory: nothing asks Android again.
        list.apps.value
        runCurrent()
        assertEquals(1, source.fullQueries)
    }

    @Test
    fun beforeTheFirstReadWithNothingKeptNothingIsKnown() = runTest {
        val list = list(FakeSource(netflix))
        assertNull(list.apps.value)
        list.start()
        runCurrent()
        assertEquals(listOf("Netflix"), labels(list))
    }

    @Test
    fun theKeptListIsThereAtOnceOnAColdStart() = runTest {
        val first = list(FakeSource(netflix, youtube))
        first.start()
        runCurrent()

        // The next start, before anything has run in the background: the page has what to show.
        val source = FakeSource(netflix, youtube)
        val second = list(source)
        assertEquals(listOf("Netflix", "YouTube"), labels(second))
        assertEquals(0, source.fullQueries)
    }

    @Test
    fun theKeptListIsCorrectedByTheSystemsList() = runTest {
        val first = list(FakeSource(netflix, youtube))
        first.start()
        runCurrent()

        // YouTube was uninstalled while the app was not running.
        val second = list(FakeSource(netflix, chrome))
        assertEquals(listOf("Netflix", "YouTube"), labels(second))
        second.start()
        runCurrent()
        assertEquals(listOf("chrome", "Netflix"), labels(second))
        assertEquals(listOf("chrome", "Netflix"), AppListCache(cacheFile()).load()?.map { it.label }?.sortedBy { it.lowercase() })
    }

    @Test
    fun anInstalledAppAppears() = runTest {
        val source = FakeSource(netflix)
        val list = list(source)
        list.start()
        runCurrent()
        source.installed += youtube
        source.send(PackageChange.Added(youtube.packageName))
        runCurrent()
        assertEquals(listOf("Netflix", "YouTube"), labels(list))
        assertEquals("a change reads only that package", 1, source.fullQueries)
        assertEquals(listOf("Netflix", "YouTube"), AppListCache(cacheFile()).load()?.map { it.label })
    }

    @Test
    fun aRemovedAppDisappears() = runTest {
        val forgotten = mutableListOf<String>()
        val source = FakeSource(netflix, youtube)
        val list = list(source) { forgotten += it }
        list.start()
        runCurrent()
        source.installed -= youtube
        source.send(PackageChange.Removed(youtube.packageName))
        runCurrent()
        assertEquals(listOf("Netflix"), labels(list))
        assertEquals("its icon is forgotten", listOf(youtube.packageName), forgotten)
    }

    @Test
    fun aChangedAppIsReadAgain() = runTest {
        val forgotten = mutableListOf<String>()
        val source = FakeSource(netflix, youtube)
        val list = list(source) { forgotten += it }
        list.start()
        runCurrent()
        // An update renames it and adds a second launcher activity.
        source.installed -= youtube
        source.installed += app("YouTube Kids", pkg = youtube.packageName, activity = youtube.packageName + ".Kids")
        source.installed += app("YouTube TV", pkg = youtube.packageName, activity = youtube.packageName + ".Tv")
        source.send(PackageChange.Changed(youtube.packageName))
        runCurrent()
        assertEquals(listOf("Netflix", "YouTube Kids", "YouTube TV"), labels(list))
        assertEquals("its icons are read again", listOf(youtube.packageName), forgotten)
    }

    @Test
    fun aChangeThatHidesTheLauncherActivityDropsIt() = runTest {
        val source = FakeSource(netflix, youtube)
        val list = list(source)
        list.start()
        runCurrent()
        source.installed -= netflix
        source.send(PackageChange.Changed(netflix.packageName))
        runCurrent()
        assertEquals(listOf("YouTube"), labels(list))
    }

    @Test
    fun changesToThisAppAreIgnored() = runTest {
        val source = FakeSource(netflix)
        val list = list(source)
        list.start()
        runCurrent()
        source.installed += self
        source.send(PackageChange.Changed(OWN))
        runCurrent()
        assertEquals(listOf("Netflix"), labels(list))
    }

    @Test
    fun everythingChangedReadsTheWholeListAgain() = runTest {
        val source = FakeSource(netflix)
        val list = list(source)
        list.start()
        runCurrent()
        source.installed += youtube
        list.refresh()
        runCurrent()
        assertEquals(listOf("Netflix", "YouTube"), labels(list))
        assertEquals(2, source.fullQueries)
    }

    @Test
    fun aChangeDuringTheFirstReadIsNotLost() = runTest {
        val source = FakeSource(netflix)
        val list = list(source)
        list.start()
        // The callback is registered before the first read has run.
        source.installed += youtube
        source.send(PackageChange.Added(youtube.packageName))
        runCurrent()
        assertEquals(listOf("Netflix", "YouTube"), labels(list))
    }

    @Test
    fun aDamagedCacheIsIgnored() = runTest {
        cacheFile().writeText("{not json")
        val list = list(FakeSource(netflix))
        assertNull(list.apps.value)
        list.start()
        runCurrent()
        assertEquals(listOf("Netflix"), labels(list))
    }

    @Test
    fun theCacheKeepsLabelsAndComponentsOnly() {
        val cache = AppListCache(cacheFile())
        cache.save(listOf(netflix, youtube))
        assertEquals(listOf(netflix, youtube), cache.load())
        assertFalse(cacheFile().readText().contains("icon"))
    }

    @Test
    fun aPlaceholderOnlyAfterFourHundredMillisecondsWithNothingKnown() {
        assertFalse(AppsLoading.showPlaceholder(known = false, waitedMillis = 0))
        assertFalse(AppsLoading.showPlaceholder(known = false, waitedMillis = 399))
        assertTrue(AppsLoading.showPlaceholder(known = false, waitedMillis = 400))
        assertTrue(AppsLoading.showPlaceholder(known = false, waitedMillis = 5_000))
        // A known list, even an empty one, is shown as it is: never a placeholder.
        assertFalse(AppsLoading.showPlaceholder(known = true, waitedMillis = 0))
        assertFalse(AppsLoading.showPlaceholder(known = true, waitedMillis = 5_000))
        assertEquals(400L, AppsLoading.PLACEHOLDER_AFTER_MILLIS)
    }

    private companion object {
        const val OWN = "dev.privateassistant.app"
    }
}
