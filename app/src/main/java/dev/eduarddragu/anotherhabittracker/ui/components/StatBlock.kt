package dev.eduarddragu.anotherhabittracker.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.eduarddragu.anotherhabittracker.theme.NumeralsSmall

/** A number (DM Sans) with a small mono caption, e.g. "12/30" over "LAST 30 DAYS". */
@Composable
fun StatBlock(value: String, caption: String, modifier: Modifier = Modifier) {
  Column(modifier) {
    // Wraps rather than cutting at a large font size: "1h 45m" in a third of the row may need two lines.
    Text(value, style = NumeralsSmall)
    Text(caption.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
  }
}
