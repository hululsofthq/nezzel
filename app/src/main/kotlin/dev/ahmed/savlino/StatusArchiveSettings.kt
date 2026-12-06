package dev.ahmed.savlino

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.ahmed.savlino.jobs.NezzelApplication
import dev.ahmed.savlino.locale.ARCHIVE_CAPS_MB
import dev.ahmed.savlino.locale.ARCHIVE_DAYS
import dev.ahmed.savlino.locale.NezzelFormat
import dev.ahmed.savlino.ui.*
import dev.ahmed.savlino.ui.theme.Space
import dev.ahmed.savlino.ui.theme.isLargeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The opt-in statuses archive: off by default; days, space limit, space used, one-tap clear, and a delete-or-keep question when turned off. */
@Composable
internal fun StatusArchiveSettings(app: NezzelApplication, language: String) {
    val prefs = app.preferences
    var on by remember { mutableStateOf(prefs.statusArchive) }
    var days by remember { mutableIntStateOf(prefs.statusArchiveDays) }
    var cap by remember { mutableIntStateOf(prefs.statusArchiveCapMb) }
    var used by remember { mutableStateOf<Long?>(null) }
    var askOff by rememberSaveable { mutableStateOf(false) }
    var askClear by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh, on) { used = withContext(Dispatchers.IO) { app.statusArchive.usedBytes() } }
    val scope = rememberCoroutineScope()
    SettingsGroup(stringResource(R.string.archive_heading)) {
        SwitchSetting(stringResource(R.string.archive_switch), stringResource(R.string.archive_help), on, R.drawable.ic_ms_history) { value ->
            if (value) { on = true; scope.launch { app.chooseStatusArchive(true).join(); refresh++ } }
            else if ((used ?: 1) > 0) askOff = true
            // Nothing was there a moment ago: no delete (a background copy may have landed since); the trim still expires it.
            else { on = false; scope.launch { app.chooseStatusArchive(false, deleteArchive = false).join(); refresh++ } }
        }
        if (askOff) InlineAsk(stringResource(R.string.archive_off_ask), stringResource(R.string.archive_delete), stringResource(R.string.archive_off_keep),
            onYes = { askOff = false; on = false; scope.launch { app.chooseStatusArchive(false, deleteArchive = true).join(); refresh++ } },
            onNo = { askOff = false; on = false; scope.launch { app.chooseStatusArchive(false, deleteArchive = false).join(); refresh++ } })
        if (on) {
            ArchiveChoice(stringResource(R.string.archive_days_title), ARCHIVE_DAYS, days,
                { stringResource(when (it) { 1 -> R.string.archive_days_1; 3 -> R.string.archive_days_3; else -> R.string.archive_days_7 }) }) {
                days = it; prefs.statusArchiveDays = it; scope.launch { app.statusArchiveChanged().join(); refresh++ }
            }
            ArchiveChoice(stringResource(R.string.archive_cap_title), ARCHIVE_CAPS_MB, cap,
                { NezzelFormat.size(it * 1_000_000L, language) }, help = stringResource(R.string.archive_cap_help)) {
                cap = it; prefs.statusArchiveCapMb = it; scope.launch { app.statusArchiveChanged().join(); refresh++ }
            }
        }
        val bytes = used
        if (on || (bytes ?: 0) > 0) {
            SettingsRow(stringResource(R.string.archive_used_title), icon = R.drawable.ic_ms_folder,
                note = bytes?.let { if (it > 0) stringResource(R.string.archive_used, NezzelFormat.size(it, language)) else stringResource(R.string.archive_empty) },
                liveNote = true)
        }
        if ((bytes ?: 0) > 0 && !askOff) {
            if (askClear) InlineAsk(stringResource(R.string.archive_clear_ask), stringResource(R.string.archive_delete), stringResource(R.string.cancel),
                onYes = { askClear = false; scope.launch { app.clearStatusArchive(); refresh++ } },
                onNo = { askClear = false })
            else SettingsNavRow(stringResource(R.string.archive_clear), R.drawable.ic_ms_delete, chevron = false) { askClear = true }
        }
    }
}

/** A question inside the list, no system dialog: the first button is the default and filled. */
@Composable
private fun InlineAsk(question: String, yes: String, no: String, onYes: () -> Unit, onNo: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text(question, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Button(onYes, Modifier.heightIn(min = 48.dp)) { Text(yes) }
            TextButton(onNo, Modifier.heightIn(min = 48.dp)) { Text(no) }
        }
    }
}

/** A title and one tap among three values, laid out like the parallel-downloads row. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArchiveChoice(title: String, values: List<Int>, selected: Int, label: @Composable (Int) -> String, help: String? = null,
                          onPick: (Int) -> Unit) = Column {
    SettingsRow(title, body = help)
    val indent = if (isLargeText()) Space.l else Space.l + 24.dp + Space.l
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(start = indent, end = Space.l, bottom = Space.m)) {
        values.forEachIndexed { index, value ->
            val text = label(value)
            val spoken = "$title, $text"
            SegmentedButton(value == selected, { onPick(value) }, SegmentedButtonDefaults.itemShape(index, values.size),
                Modifier.heightIn(min = 48.dp).semantics { contentDescription = spoken }) { Text(text) }
        }
    }
}
