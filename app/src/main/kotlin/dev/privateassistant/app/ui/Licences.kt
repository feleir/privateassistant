package dev.privateassistant.app.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.privateassistant.app.R
import dev.privateassistant.core.Project
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One text on the Open-source licences page and its file under `assets/licenses/`, which the build fills (the
 * `licenceAssets` task in app/build.gradle.kts): the notices first, then each licence text, then the notices the
 * native libraries bring.
 */
enum class LicenceDoc(@StringRes val titleRes: Int, val file: String) {
    THIRD_PARTY(R.string.licences_doc_third_party, "THIRD_PARTY_NOTICES.txt"),
    NOTICE(R.string.licences_doc_notice, "NOTICE.txt"),
    GPL(R.string.licences_doc_gpl, "GPL-3.0-or-later.txt"),
    APACHE(R.string.licences_doc_apache, "Apache-2.0.txt"),
    MIT(R.string.licences_doc_mit, "MIT.txt"),
    BSD(R.string.licences_doc_bsd, "BSD-3-Clause.txt"),
    CC_BY_4(R.string.licences_doc_cc_by_4, "CC-BY-4.0.txt"),
    CC_BY_SA_4(R.string.licences_doc_cc_by_sa_4, "CC-BY-SA-4.0.txt"),
    CC_BY_3(R.string.licences_doc_cc_by_3, "CC-BY-3.0.txt"),
    UNICODE(R.string.licences_doc_unicode, "Unicode-3.0.txt"),
    LITERT_LM(R.string.licences_doc_litertlm, "LiteRT-LM-THIRD_PARTY_NOTICE.txt"),
    LITERT_LM_LICENCE(R.string.licences_doc_litertlm_licence, "LiteRT-LM-LICENSE.txt"),
    ONNX_RUNTIME(R.string.licences_doc_onnxruntime, "onnxruntime-ThirdPartyNotices.txt"),
    ONNX_RUNTIME_LICENCE(R.string.licences_doc_onnxruntime_licence, "onnxruntime-LICENSE.txt"),
    ;

    val assetPath: String get() = "licenses/$file"
}

/** Lines on one page of a text: LiteRT-LM's notices are 2 MB, far too long for one piece of text on screen. */
const val LICENCE_LINES_PER_PAGE = 300

/** [text] in pages of [linesPerPage] lines, with Windows line ends made plain; one empty page for an empty text. */
fun licencePages(text: String, linesPerPage: Int = LICENCE_LINES_PER_PAGE): List<String> =
    text.replace("\r\n", "\n").replace('\r', '\n').trimEnd().lines().chunked(linesPerPage).map { it.joinToString("\n") }

/**
 * Settings → Tablet & privacy → Privacy → Open-source licences: the GPL statement with where the source is, the
 * attributions the online sources ask for, and every notice and licence text, shown as plain text read from the APK.
 * A text opens in place of the list; Back or the link above it returns to the list.
 */
@Composable
internal fun LicencesPage() {
    var open by rememberSaveable { mutableStateOf<LicenceDoc?>(null) }
    BackHandler(enabled = open != null) { open = null }
    val doc = open
    if (doc == null) LicenceList { open = it } else LicenceText(doc) { open = null }
}

@Composable
private fun LicenceList(onOpen: (LicenceDoc) -> Unit) {
    val context = LocalContext.current
    val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0" }
    Note(stringResource(R.string.licences_intro))
    SubHeading(stringResource(R.string.licences_gpl_heading))
    Text(stringResource(R.string.licences_gpl), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
    // An address, the same in every language.
    Text(Project.releaseUrl(version), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    Note(stringResource(R.string.licences_gpl_source_note))
    SubHeading(stringResource(R.string.licences_data_heading))
    Text(stringResource(R.string.licences_data), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = Dim.Measure))
    SubHeading(stringResource(R.string.licences_texts_heading))
    RowGroup {
        LicenceDoc.entries.forEachIndexed { i, doc ->
            if (i > 0) RowGap()
            NavRow(stringResource(doc.titleRes), null) { onOpen(doc) }
        }
    }
}

/** One text, a page at a time, each page brought to the top of the screen. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LicenceText(doc: LicenceDoc, onClose: () -> Unit) {
    val context = LocalContext.current
    val pages by produceState<List<String>?>(null, doc) {
        value = withContext(Dispatchers.IO) {
            runCatching { context.assets.open(doc.assetPath).bufferedReader().use { licencePages(it.readText()) } }.getOrDefault(emptyList())
        }
    }
    var page by rememberSaveable(doc) { mutableIntStateOf(0) }
    val top = remember { BringIntoViewRequester() }
    LaunchedEffect(doc, page, pages != null) { top.bringIntoView() }
    // The way back and the text's name, brought into view when a text or a page opens.
    Column(Modifier.bringIntoViewRequester(top)) {
        BackLink(stringResource(R.string.settingsnav_section_licences), onClose)
        Text(stringResource(doc.titleRes), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    }
    val all = pages
    when {
        all == null -> Note(stringResource(R.string.licences_loading))
        all.isEmpty() -> Problem(stringResource(R.string.licences_missing))
        else -> {
            val at = page.coerceIn(0, all.lastIndex)
            if (all.size > 1) Note(stringResource(R.string.licences_page_of, at + 1, all.size))
            Text(all[at], style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            if (all.size > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    QuietButton(stringResource(R.string.licences_previous_page), enabled = at > 0) { page = at - 1 }
                    QuietButton(stringResource(R.string.licences_next_page), enabled = at < all.lastIndex) { page = at + 1 }
                }
            }
        }
    }
}
