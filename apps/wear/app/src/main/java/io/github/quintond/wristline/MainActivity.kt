package io.github.quintond.wristline

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text

class MainActivity : ComponentActivity() {
  private val model by viewModels<HomeModel>()
  private val question = NotifyQuestion(this) { FollowService.start(this) }

  /** An always-on display can keep this screen started for hours after the user looked away. */
  private val display = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) =
      if (intent.action == Intent.ACTION_SCREEN_OFF) model.close() else model.open()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // Android does not bring the service back after a restart of the watch.
    UnderWay(this).tellCutOff()
    setContent {
      WristlineTheme {
        HomeScreen(model, question, ::startActivity)
      }
    }
  }

  override fun onStart() {
    super.onStart()
    model.open()
    registerReceiver(display, IntentFilter(Intent.ACTION_SCREEN_OFF))
    registerReceiver(display, IntentFilter(Intent.ACTION_SCREEN_ON))
  }

  override fun onStop() {
    super.onStop()
    unregisterReceiver(display)
    model.close()
  }
}

/** Tight, so that the smallest round screen shows that a second thread waits. */
@Composable
private fun HomeScreen(model: HomeModel, question: NotifyQuestion, onOpen: (Intent) -> Unit) {
  val context = LocalContext.current
  val sending = SendModel.sending
  // One that has arrived is gone, and one that has not can be sent again.
  LaunchedEffect(sending) { model.readUnsent() }
  // Dictate listens at once, so it may not take the second tap on Done. FollowButton guards itself.
  ScrollingColumn(edge = 26.dp, gap = 4.dp, onlyOpens = true) {
    val count = model.waiting.size
    Text(
      if (count == 0) {
        stringResource(R.string.app_name)
      } else {
        pluralStringResource(R.plurals.need_you, count, count)
      },
      style = MaterialTheme.typography.titleLarge,
      textAlign = TextAlign.Center
    )
    Detail(stringResource(R.string.unofficial))
    WaitingThreads(model) { onOpen(AskActivity.intent(context, it)) }
    for (working in model.working) {
      ThreadButton(
        working.title,
        R.string.working,
        model.computerOf(working.environmentId),
        working.project
      ) {
        onOpen(ThreadActivity.intent(context, working))
      }
    }
    if (model.isActive || FollowService.isRunning) FollowButton(question)
    Button(onClick = { onOpen(Intent(context, DictateActivity::class.java)) }) {
      Text(stringResource(R.string.dictate))
    }
    for ((recording, replyTo) in model.unsent) {
      FilledTonalButton(onClick = { onOpen(SendActivity.intent(context, recording)) }) {
        Column {
          val label = replyTo?.label ?: R.string.send_recording
          Text(stringResource(if (recording in sending) R.string.sending else label))
          if (replyTo != null || model.unsent.size > 1) {
            Text(
              replyTo?.title ?: recordedAt(recording),
              overflow = TextOverflow.Ellipsis,
              maxLines = 1,
              style = MaterialTheme.typography.labelSmall
            )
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
    if (model.paired.isNotEmpty()) {
      FilledTonalButton(onClick = { onOpen(Intent(context, RemoveActivity::class.java)) }) {
        Text(stringResource(R.string.remove_computer), textAlign = TextAlign.Center)
      }
    }
  }
}

@Composable
private fun WaitingThreads(model: HomeModel, onOpen: (Waiting) -> Unit) {
  for (waiting in model.waiting) {
    val computer = model.computerOf(waiting.environmentId)
    if (waiting.isElsewhere) {
      val name = listOfNotNull(waiting.title, computer).joinToString()
      Detail("$name: ${stringResource(R.string.approval_elsewhere)}")
      continue
    }
    val status = if (waiting.isQuestion) R.string.has_question else R.string.needs_approval
    ThreadButton(waiting.title, status, computer, waiting.project) { onOpen(waiting) }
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
private fun ThreadButton(
  title: String,
  status: Int,
  computer: String?,
  project: String?,
  onClick: () -> Unit
) {
  FilledTonalButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth()) {
      Text(title, overflow = TextOverflow.Ellipsis, maxLines = 2)
      Text(
        listOfNotNull(stringResource(status), computer, project).joinToString(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        overflow = TextOverflow.Ellipsis,
        // Addresses are long, and those of two computers can start alike.
        maxLines = if (computer == null) 1 else 3,
        style = MaterialTheme.typography.labelSmall
      )
    }
  }
}
