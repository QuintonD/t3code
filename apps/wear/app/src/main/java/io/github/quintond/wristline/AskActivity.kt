package io.github.quintond.wristline

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import java.io.File

/** Shows what an agent waits for, and takes the answer. */
class AskActivity : ComponentActivity() {
  private val model by viewModels<AskModel> {
    val environmentId = intent.getStringExtra(ENVIRONMENT)!!
    val threadId = intent.getStringExtra(THREAD)!!
    viewModelFactory { initializer { AskModel(application, environmentId, threadId) } }
  }

  private val say = registerForActivityResult(StartActivityForResult()) { result ->
    result.data?.run {
      val recording = File(getStringExtra(SayActivity.RECORDING)!!)
      model.hear(getStringExtra(SayActivity.ASKED)!!, recording)
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val title = intent.getStringExtra(TITLE)!!
    setContent {
      WristlineTheme {
        AskScreen(
          model,
          title,
          onSay = { say.launch(SayActivity.intent(this, it)) },
          onDone = ::finish
        )
      }
    }
  }

  internal companion object {
    private const val ENVIRONMENT = "environment"
    private const val THREAD = "thread"
    private const val TITLE = "title"

    fun intent(context: Context, waiting: Waiting): Intent =
      Intent(context, AskActivity::class.java)
        .putExtra(ENVIRONMENT, waiting.environmentId)
        .putExtra(THREAD, waiting.threadId)
        .putExtra(TITLE, waiting.title)
  }
}

@Composable
private fun AskScreen(
  model: AskModel,
  title: String,
  onSay: (asked: String) -> Unit,
  onDone: () -> Unit
) {
  when (val state = model.state) {
    AskState.Loading -> ScrollingColumn { Announced(stringResource(R.string.loading)) }
    AskState.Sending -> ScrollingColumn { Announced(stringResource(R.string.sending)) }
    is AskState.Failed -> Notice(state.problem, R.string.try_again, model::load)
    is AskState.Open -> key(state) {
      when (val ask = state.ask) {
        is Approval -> Request(title, ask, state.refusal) { model.send(Answer(ask, it)) }
        is Questions -> QuestionScreen(model, title, state, ask, onSay)
      }
    }
    is AskState.Unsure ->
      Notice(state.problem, R.string.try_again) { model.send(state.answer) }
    is AskState.Answered ->
      Notice(state.done, R.string.done, onDone)
    AskState.Closed -> Notice(R.string.approval_closed, R.string.done, onDone)
  }
}

/** The buttons come after all of the text, so that nobody approves what they did not pass. */
@Composable
private fun Request(
  title: String,
  approval: Approval,
  refusal: String?,
  answer: (approves: Boolean) -> Unit
) {
  ScrollingColumn {
    refusal?.let { Announced(stringResource(R.string.send_answered, it)) }
    Detail(title)
    Text(
      approval.app ?: stringResource(question(approval.kind)),
      style = MaterialTheme.typography.titleMedium,
      textAlign = TextAlign.Center
    )
    Text(
      approval.text ?: stringResource(R.string.approval_unreadable),
      modifier = Modifier
        .fillMaxWidth()
        .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(12.dp))
        .padding(10.dp),
      fontFamily = FontFamily.Monospace.takeIf { approval.text != null },
      style = MaterialTheme.typography.bodySmall
    )
    approval.remarks.forEach { Detail(it) }
    if (!approval.canApprove && !approval.canDecline) {
      Detail(stringResource(R.string.approval_elsewhere))
    }
    if (approval.canApprove) {
      Button(onClick = { answer(true) }, modifier = Modifier.fillMaxWidth()) {
        Centred(R.string.approve)
      }
    }
    if (approval.canDecline) {
      FilledTonalButton(onClick = { answer(false) }, modifier = Modifier.fillMaxWidth()) {
        Centred(R.string.decline)
      }
    }
  }
}

@Composable
internal fun Centred(text: Int) {
  Text(stringResource(text), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
}

private fun question(kind: String) = when (kind) {
  "command" -> R.string.approve_command
  "file-read" -> R.string.approve_read
  "file-change" -> R.string.approve_change
  "mcp-elicitation" -> R.string.approve_tool
  else -> R.string.approve_other
}
