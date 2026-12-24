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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text

class MainActivity : ComponentActivity() {
  private val model by viewModels<HomeModel>()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent {
      WristlineTheme {
        HomeScreen(model, ::startActivity)
      }
    }
  }

  override fun onResume() {
    super.onResume()
    model.refresh()
  }
}

@Composable
private fun HomeScreen(model: HomeModel, onOpen: (Intent) -> Unit) {
  val context = LocalContext.current
  ScrollingColumn {
    val count = model.waiting.size
    Text(
      if (count == 0) {
        stringResource(R.string.app_name)
      } else {
        pluralStringResource(R.plurals.need_you, count, count)
      },
      style = MaterialTheme.typography.titleLarge
    )
    Detail(stringResource(R.string.unofficial))
    WaitingThreads(model) { onOpen(AskActivity.intent(context, it)) }
    for (working in model.working) {
      ThreadButton(working.title, R.string.working, working.project) {
        onOpen(ThreadActivity.intent(context, working))
      }
    }
    if (model.isActive || FollowService.isRunning) FollowButton()
    Button(onClick = { onOpen(Intent(context, DictateActivity::class.java)) }) {
      Text(stringResource(R.string.dictate))
    }
    for (recording in model.unsent) {
      FilledTonalButton(onClick = { onOpen(SendActivity.intent(context, recording)) }) {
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
    FilledTonalButton(onClick = { onOpen(Intent(context, PairActivity::class.java)) }) {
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
    ThreadButton(waiting.title, status, waiting.project) { onOpen(waiting) }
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

@Composable
private fun ThreadButton(title: String, status: Int, project: String?, onClick: () -> Unit) {
  FilledTonalButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth()) {
      Text(title, overflow = TextOverflow.Ellipsis, maxLines = 2)
      Text(
        listOfNotNull(stringResource(status), project).joinToString(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelSmall
      )
    }
  }
}
