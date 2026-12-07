package dev.ahmed.savlino.ui

import android.os.Build
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.ahmed.savlino.BuildConfig
import dev.ahmed.savlino.R
import dev.ahmed.savlino.locale.NezzelFormat
import dev.ahmed.savlino.report.Idea
import dev.ahmed.savlino.ui.theme.Space

/** What "Suggest an idea" shows it sends; the same values go into [Idea.json]. */
internal class IdeaContext(val appVersion: String, val language: String, val android: String, val sdk: Int, val manufacturer: String?) {
    companion object {
        fun current(language: String) = IdeaContext(BuildConfig.VERSION_NAME, language, Build.VERSION.RELEASE, Build.VERSION.SDK_INT, Build.MANUFACTURER)
    }
}

/** "Suggest an idea" from Settings. Nothing leaves the phone before Send; [onSend] gets the finished payload. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun IdeaSheet(suggestedSite: String?, context: IdeaContext, onDismiss: () -> Unit, onSend: (String) -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = 0.dp) {
        IdeaSheetContent(suggestedSite, context, onSend)
    }
}

private val cards = listOf(
    Triple(Idea.Kind.OWN_MUSIC, R.string.idea_own_music, R.drawable.ic_music),
    Triple(Idea.Kind.SITE, R.string.idea_site, R.drawable.ic_ms_language),
    Triple(Idea.Kind.PLAYER, R.string.idea_player, R.drawable.ic_ms_smart_display),
    Triple(Idea.Kind.OTHER, R.string.idea_other, R.drawable.ic_ms_edit),
)

/** Labels sit on the border even when empty, as in the mock, so a field never reads as a bare box. */
@OptIn(ExperimentalMaterial3Api::class)
private val pinnedLabel = TextFieldLabelPosition.Attached(alwaysMinimize = true)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun IdeaSheetContent(suggestedSite: String?, context: IdeaContext, onSend: (String) -> Unit) {
    // Saved as names: an enum list restored from a Bundle is not worth the cast risk.
    var picked by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val kinds = picked.mapNotNull { name -> Idea.Kind.entries.firstOrNull { it.name == name } }.toSet()
    var otherSite by rememberSaveable { mutableStateOf(suggestedSite == null) }
    // TextFieldState: the only field form that can keep its label on the border while empty.
    val typedSite = rememberTextFieldState()
    val more = rememberTextFieldState()
    val text = more.text.toString()
    // animateContentSize: the sheet grows smoothly when the site part opens or the chip swaps for the field.
    Column(Modifier.fillMaxWidth().animateContentSize().verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding()
        .padding(start = Space.l, end = Space.l, bottom = Space.xl).testTag("idea_sheet"),
        verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.idea_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.idea_pick), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        cards.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                row.forEach { (kind, label, icon) ->
                    IdeaCard(stringResource(label), icon, kind in kinds, Modifier.weight(1f).fillMaxHeight()) { on ->
                        picked = if (on) picked + kind.name else picked - kind.name
                    }
                }
            }
        }
        AnimatedVisibility(Idea.Kind.SITE in kinds) {
            Column(Modifier.animateContentSize(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                Text(stringResource(R.string.idea_which_site), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (suggestedSite != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        FilterChip(!otherSite, { otherSite = false }, {
                            Text(NezzelFormat.isolate(suggestedSite), style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr))
                        }, Modifier.heightIn(min = 48.dp))
                        FilterChip(otherSite, { otherSite = true }, { Text(stringResource(R.string.idea_other_site)) }, Modifier.heightIn(min = 48.dp))
                    }
                    if (!otherSite) Text(stringResource(R.string.idea_site_why), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (otherSite) OutlinedTextField(typedSite, Modifier.fillMaxWidth().testTag("idea_site_field"),
                    textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr), labelPosition = pinnedLabel,
                    label = { Text(stringResource(R.string.idea_site_field)) }, inputTransformation = InputTransformation.maxLength(100),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), lineLimits = TextFieldLineLimits.SingleLine)
            }
        }
        OutlinedTextField(more, Modifier.fillMaxWidth().heightIn(min = 96.dp).testTag("idea_text"),
            textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Content), labelPosition = pinnedLabel,
            label = { Text(stringResource(R.string.idea_more)) }, inputTransformation = InputTransformation.maxLength(Idea.TEXT_CAP),
            lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 6))
        SentWith(context)
        Button({
            val site = if (otherSite) typedSite.text.toString() else suggestedSite
            onSend(Idea.json(kinds, site, text, context.appVersion, context.language, context.sdk, context.manufacturer))
        }, Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("idea_send"), enabled = Idea.canSend(kinds, text)) {
            Text(stringResource(R.string.idea_send))
        }
    }
}

/** Big multi-select card: TalkBack reads it as a checkbox, so the picked state is announced. */
@Composable
private fun IdeaCard(label: String, @DrawableRes icon: Int, selected: Boolean, modifier: Modifier, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    // One min height for both rows, sized for a 2-line label (Arabic wraps the music card).
    Surface(modifier.heightIn(min = 108.dp), shape = MaterialTheme.shapes.large,
        color = if (selected) colors.primaryContainer else colors.surfaceContainerLowest,
        border = if (selected) BorderStroke(2.dp, colors.primary) else BorderStroke(1.dp, colors.outlineVariant)) {
        Box(Modifier.fillMaxSize().toggleable(selected, role = Role.Checkbox, onValueChange = onChange).padding(Space.m)) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                Icon(painterResource(icon), null, Modifier.size(26.dp), tint = colors.primary)
                Text(label, Modifier.padding(top = Space.s), style = MaterialTheme.typography.bodyLarge,
                    color = if (selected) colors.onPrimaryContainer else colors.onSurface)
            }
            if (selected) Icon(Icons.Filled.CheckCircle, null, Modifier.align(Alignment.TopEnd).size(20.dp), tint = colors.primary)
        }
    }
}

@Composable
private fun SentWith(context: IdeaContext) {
    @StringRes val languageName = when (context.language) { "ar" -> R.string.language_ar; "fr" -> R.string.language_fr; else -> R.string.language_en }
    val brand = Idea.brand(context.manufacturer).replaceFirstChar { it.uppercaseChar() }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(horizontal = Space.m, vertical = Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Icon(Icons.Filled.Lock, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.idea_sent_with), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            }
            Text(stringResource(R.string.idea_sent_values, NezzelFormat.isolate(context.appVersion), stringResource(languageName),
                NezzelFormat.isolate(context.android), NezzelFormat.isolate(brand)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
