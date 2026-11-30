package dev.privateassistant.app

import android.app.Instrumentation
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.privateassistant.app.data.ApiKeyVault
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Puts the household's Watchmode key on the tablet without typing it (docs/TV.md, "What to watch", "Putting the key on
 * the tablet"). Test code only: it is in the androidTest APK, never in the app.
 *
 * ```
 * adb push watchmode.key /data/local/tmp/watchmode.key
 * adb shell am instrument -w --user 10 -e class dev.privateassistant.app.ImportWatchmodeKey \
 *   -e file /data/local/tmp/watchmode.key [-e country CH] [-e enable true] \
 *   dev.privateassistant.app.test/androidx.test.runner.AndroidJUnitRunner
 * ```
 *
 * It reads the key from `file` (spaces and line ends around it removed), stores it through the app's own
 * [ApiKeyVault] (sealed by the Android Keystore, in the no-backup folder), and deletes the file, also when anything
 * fails. The file belongs to the shell user, which the app cannot delete for, so it is read and removed through the
 * instrumentation's shell (`UiAutomation.executeShellCommand`, `cat` and `rm -f`): nothing is ever run on the TV box.
 * It reports only "stored, ends in ••••XXXX" and whether the file is gone; the key is never logged, printed or reported.
 *
 * Arguments (`-e name value`): `file` (default `/data/local/tmp/watchmode.key`; only a plain file name under
 * `/data/local/tmp/` is accepted), `country` (one of the countries in `tv/watch-links.json`: CH or ES), `enable`
 * (`true` switches "Find what to watch online" on).
 */
@RunWith(AndroidJUnit4::class)
class ImportWatchmodeKey {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args: Bundle = InstrumentationRegistry.getArguments()

    private fun report(line: String) {
        instrumentation.sendStatus(0, Bundle().apply {
            putString(Instrumentation.REPORT_KEY_STREAMRESULT, "ImportWatchmodeKey: $line\n")
        })
    }

    /** Runs [command] as the shell user and returns what it printed. Only for `cat` and `rm` of the one file. */
    private fun shell(command: String): String {
        val out = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    @Test
    fun importKey() {
        val path = args.getString("file") ?: DEFAULT_FILE
        if (!SAFE_PATH.matches(path)) fail("file must be a plain file name under /data/local/tmp/")
        val problem: String? = try {
            store(path)
        } finally {
            shell("rm -f $path")
            // `ls` of a missing file prints nothing on stdout.
            val gone = shell("ls $path").isBlank()
            report(if (gone) "source file deleted" else "could not delete $path: run adb shell rm $path")
        }
        if (problem != null) fail(problem)
    }

    /** Stores the key from [path]; a problem in words, or null when it is stored. Never says the key. */
    private fun store(path: String): String? {
        val key = shell("cat $path").trim()
        if (key.isEmpty()) return "no key in $path (missing or empty)"
        if (!ApiKeyVault.looksLikeKey(key)) return "the file does not hold a key on one line (8 to 200 characters, no spaces)"
        val graph = (instrumentation.targetContext.applicationContext as App).graph
        val watch = graph.whatToWatch
        if (!watch.storeKey(key)) return "the key could not be stored"
        if (watch.vault.read() != key) return "the key was stored but does not read back"
        args.getString("country")?.uppercase()?.let { country ->
            if (country !in watch.links.countries) return "country must be one of ${watch.links.countries}"
            watch.setCountry(country)
            report("country $country")
        }
        if (args.getString("enable") == "true") {
            watch.setOn(true)
            report("Find what to watch online: on")
        }
        report("stored, ends in ••••${key.takeLast(4)}")
        return null
    }

    private companion object {
        const val DEFAULT_FILE = "/data/local/tmp/watchmode.key"
        val SAFE_PATH = Regex("""/data/local/tmp/[A-Za-z0-9._-]{1,64}""")
    }
}
