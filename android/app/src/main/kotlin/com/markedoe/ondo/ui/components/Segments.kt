package com.markedoe.ondo.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.markedoe.ondo.ui.tv.TvChip
import com.markedoe.ondo.ui.tv.isTelevision
import com.markedoe.ondo.ui.tv.keepsToItsLine

/**
 * One choice among a few ([options], each value with its words), side by side across the page. On a TV, chips as every
 * other choice there: the chosen one white with a check mark, the one the remote is on ringed and grown, chosen or not
 * ([TvChip]); Material's segments only turned a little lighter under the remote.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> Segments(options: List<Pair<T, String>>, chosen: T, onChoose: (T) -> Unit, modifier: Modifier = Modifier) {
    if (isTelevision()) {
        // Room above and below for the focused chip, grown, and its ring.
        Row(modifier.fillMaxWidth().padding(vertical = 6.dp).keepsToItsLine(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for ((value, words) in options) {
                val on = value == chosen
                TvChip(words, onClick = { onChoose(value) }, modifier = Modifier.semantics { selected = on }, selected = on, icon = Icons.Rounded.Check.takeIf { on })
            }
        }
        return
    }
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        options.forEachIndexed { index, (value, words) ->
            SegmentedButton(selected = value == chosen, onClick = { onChoose(value) }, shape = SegmentedButtonDefaults.itemShape(index, options.size)) {
                Text(words, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
