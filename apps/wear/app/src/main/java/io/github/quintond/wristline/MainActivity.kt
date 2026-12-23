package io.github.quintond.wristline

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import java.io.File

class MainActivity : ComponentActivity() {
  private var paired by mutableStateOf(emptyList<String>())
  private var unsent by mutableStateOf(emptyList<File>())

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent {
      WristlineTheme {
        HomeScreen(
          paired,
          onDictate = { startActivity(Intent(this, DictateActivity::class.java)) },
          unsent,
          onSend = { startActivity(SendActivity.intent(this, it)) },
          onPair = { startActivity(Intent(this, PairActivity::class.java)) }
        )
      }
    }
  }

  override fun onResume() {
    super.onResume()
    paired = Pairings(this).all().map { it.address.shown() }
    unsent = SendModel.unsent(this)
  }
}

@Composable
private fun HomeScreen(
  paired: List<String>,
  onDictate: () -> Unit,
  unsent: List<File>,
  onSend: (File) -> Unit,
  onPair: () -> Unit
) {
  ScrollingColumn {
    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
    Text(
      stringResource(R.string.unofficial),
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      style = MaterialTheme.typography.bodyMedium,
      textAlign = TextAlign.Center
    )
    Button(onClick = onDictate) { Text(stringResource(R.string.dictate)) }
    for (recording in unsent) {
      FilledTonalButton(onClick = { onSend(recording) }) {
        Column {
          Text(stringResource(R.string.send_recording))
          if (unsent.size > 1) {
            Text(recordedAt(recording), style = MaterialTheme.typography.labelSmall)
          }
        }
      }
    }
    if (paired.isNotEmpty()) {
      Text(
        stringResource(R.string.paired_with, paired.joinToString()),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center
      )
    }
    FilledTonalButton(onClick = onPair) {
      Text(stringResource(R.string.pair_a_computer), textAlign = TextAlign.Center)
    }
  }
}
