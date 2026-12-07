package dev.ahmed.savlino.listen

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.ahmed.savlino.R
import dev.ahmed.savlino.locale.NezzelFormat
import androidx.media3.session.R as Media3

const val PLAY_ALL_TAG = "listen_play_all"

/** Downloads › Audio: Play all and Shuffle, side by side; at large text they wrap onto two lines rather than cut. */
@Composable
fun PlayAllRow(count: Int, language: String, onPlayAll: () -> Unit, onShuffle: () -> Unit) {
    val described = pluralStringResource(R.plurals.listen_play_all_count, count, NezzelFormat.count(count, language))
    Row(Modifier.fillMaxWidth().testTag(PLAY_ALL_TAG), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onPlayAll, Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = described },
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
            Icon(painterResource(Media3.drawable.media3_icon_play), null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.listen_play_all), textAlign = TextAlign.Center)
        }
        FilledTonalButton(onShuffle, Modifier.weight(1f).heightIn(min = 48.dp), contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
            Icon(painterResource(Media3.drawable.media3_icon_shuffle_on), null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.listen_shuffle), textAlign = TextAlign.Center)
        }
    }
}
