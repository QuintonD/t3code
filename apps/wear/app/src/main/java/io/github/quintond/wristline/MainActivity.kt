package io.github.quintond.wristline

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import java.io.File

class MainActivity : ComponentActivity() {
  private val model by viewModels<HomeModel>()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent {
      WristlineTheme {
        HomeScreen(
          model,
          onAsk = { startActivity(AskActivity.intent(this, it)) },
          onDictate = { startActivity(Intent(this, DictateActivity::class.java)) },
          onSend = { startActivity(SendActivity.intent(this, it)) },
          onPair = { startActivity(Intent(this, PairActivity::class.java)) }
        )
      }
    }
  }

  override fun onResume() {
    super.onResume()
    model.refresh()
  }
}

@Composable
private fun HomeScreen(
  model: HomeModel,
  onAsk: (Waiting) -> Unit,
  onDictate: () -> Unit,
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
    WaitingThreads(model, onAsk)
    if (model.isActive || FollowService.isRunning) FollowButton()
    Button(onClick = onDictate) { Text(stringResource(R.string.dictate)) }
    for (recording in model.unsent) {
      FilledTonalButton(onClick = { onSend(recording) }) {
        Column {
          Text(stringResource(R.string.send_recording))
          if (model.unsent.size > 1) {
            Text(recordedAt(recording), style = MaterialTheme.typography.labelSmall)
          }
        }
      }
    }
    if (model.paired.isNotEmpty()) {
      val names = model.paired.joinToString { it.address.shown() }
      Detail(stringResource(R.string.paired_with, names))
    }
    FilledTonalButton(onClick = onPair) {
      Text(stringResource(R.string.pair_a_computer), textAlign = TextAlign.Center)
    }
  }
}

@Composable
private fun WaitingThreads(model: HomeModel, onOpen: (Waiting) -> Unit) {
  for (waiting in model.waiting) {
    if (waiting.isElsewhere) {
      Detail("${waiting.title}: ${stringResource(R.string.approval_elsewhere)}")
      continue
    }
    val status = if (waiting.isQuestion) R.string.has_question else R.string.needs_approval
    FilledTonalButton(onClick = { onOpen(waiting) }, modifier = Modifier.fillMaxWidth()) {
      Column {
        Text(waiting.title, overflow = TextOverflow.Ellipsis, maxLines = 2)
        Text(
          listOfNotNull(stringResource(status), waiting.project).joinToString(),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          style = MaterialTheme.typography.labelSmall
        )
      }
    }
  }
  if (model.isAsking) Detail(stringResource(R.string.loading))
  for ((pairing, problem) in model.failed) {
    val name = pairing.address.shown()
    Detail(
      if (problem == null) {
        stringResource(R.string.not_checked, name)
      } else {
        "$name: ${stringResource(problem)}"
      }
    )
  }
}
