package io.github.quintond.wristline

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import java.io.File
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** Shows what an agent waits for, and takes the answer. */
class AskActivity : ComponentActivity() {
  private val model by viewModels<AskModel> {
    val subject = NamedThread(
      intent.getStringExtra(ENVIRONMENT)!!,
      intent.getStringExtra(THREAD)!!,
      intent.getStringExtra(TITLE)!!,
      intent.getStringExtra(PROJECT)
    )
    val requestId = intent.getStringExtra(REQUEST)
    val tapped = tapped()
    val unsent = intent.getStringExtra(UNSENT)?.let {
      Unsent(intent.getStringExtra(ASKED)!!, File(it), asksToSend = !isRepeated())
    }
    viewModelFactory {
      initializer { AskModel(application, subject, requestId, tapped, unsent) }
    }
  }

  private val say = registerForActivityResult(StartActivityForResult()) { result ->
    result.data?.run {
      val recording = File(getStringExtra(SayActivity.RECORDING)!!)
      model.hearing.hear(getStringExtra(SayActivity.ASKED)!!, recording)
    }
  }

  private val question = NotifyQuestion(this)

  private var isNew = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    isNew = savedInstanceState == null
    val place = placeOf(this, intent.getStringExtra(ENVIRONMENT)!!, intent.getStringExtra(PROJECT))
    val about = listOfNotNull(intent.getStringExtra(TITLE)!!, place).joinToString("\n")
    // Now, because the content can wait until the watch is unlocked, and a tap before that is void.
    val model = model
    setContent {
      if (model.state == AskState.Sending) LaunchedEffect(Unit) { question.ask() }
      WristlineTheme {
        AskScreen(
          model,
          about,
          onSay = ::listen,
          onDone = ::finish
        )
      }
    }
    lifecycleScope.launch { snapshotFlow { model.state }.drop(1).collect { closeIfDone() } }
  }

  override fun onStart() {
    super.onStart()
    model.onScreen(true)
  }

  override fun onStop() {
    super.onStop()
    if (!isChangingConfigurations) model.onScreen(false)
    closeIfDone()
  }

  /** For Done and Back, but not when Android removes this screen for that of another alert. */
  override fun finish() {
    model.onRead()
    super.finish()
  }

  /**
   * Left open, it would lie in front of home and hide the next request. A refusal stays until the
   * user dismisses it, because they may think that their answer counted.
   */
  private fun closeIfDone() {
    val state = model.state
    val isDone = state is AskState.Answered || (state is AskState.Closed && state.refusedId == null)
    val isLeft = !question.isOpen && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    if (isDone && isLeft && !isChangingConfigurations) finish()
  }

  private fun listen(asked: String) {
    model.onRead()
    val replyTo = ReplyTo(
      intent.getStringExtra(ENVIRONMENT)!!,
      intent.getStringExtra(THREAD)!!,
      intent.getStringExtra(TITLE)!!,
      intent.getStringExtra(PROJECT),
      asked
    )
    say.launch(SayActivity.intent(this, asked, replyTo))
  }

  /** Android does so when it rebuilds this screen, or the user finds it among the recent ones. */
  private fun isRepeated() =
    !isNew || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0

  /** What was tapped on a notification. It counts once, and not behind a lock screen. */
  private fun tapped(): Tapped? {
    val isLocked = getSystemService(KeyguardManager::class.java).isDeviceLocked
    val text = intent.getStringExtra(TEXT)
    if (isRepeated() || isLocked || text == null) return null
    val approves = intent.getBooleanExtra(APPROVES, false)
    return Tapped(intent.getStringExtra(REQUEST)!!, text, approves)
  }

  internal companion object {
    private const val ENVIRONMENT = "environment"
    private const val THREAD = "thread"
    private const val TITLE = "title"
    private const val PROJECT = "project"
    private const val REQUEST = "request"
    private const val TEXT = "text"
    private const val APPROVES = "approves"
    private const val ASKED = "asked"
    private const val UNSENT = "unsent"

    /** [requestId] is the only one to show, if the user was told which. */
    fun intent(context: Context, waiting: Waiting, requestId: String? = null): Intent =
      Intent(context, AskActivity::class.java)
        .putExtra(ENVIRONMENT, waiting.environmentId)
        .putExtra(THREAD, waiting.threadId)
        .putExtra(TITLE, waiting.title)
        .putExtra(PROJECT, waiting.project)
        .putExtra(REQUEST, requestId)
        // Android ignores extras when it compares intents. It would show the screen of an older
        // request again for the notification of a newer one.
        .setIdentifier("${waiting.environmentId}/${waiting.threadId}/${waiting.requestId}")

    /** For an answer to [requestId] that may not have arrived. */
    fun intent(context: Context, subject: NamedThread, requestId: String): Intent {
      val waiting = Waiting(
        subject.environmentId,
        subject.threadId,
        requestId,
        subject.title,
        subject.project,
        isQuestion = false,
        isElsewhere = false,
        since = null
      )
      return intent(context, waiting, requestId)
    }

    /** Goes on with the [unsent] recording of an answer to the question [asked]. */
    fun intent(context: Context, replyTo: ReplyTo, asked: String, unsent: File): Intent =
      intent(context, replyTo.subject, Questions.requestOf(asked))
        .putExtra(ASKED, asked)
        .putExtra(UNSENT, unsent.path)

    /** Answers the [approval] that a notification showed, if it is still the same. */
    fun intent(context: Context, waiting: Waiting, approval: Approval, approves: Boolean): Intent =
      intent(context, waiting, approval.requestId)
        .putExtra(TEXT, approval.whole)
        .putExtra(APPROVES, approves)
        .setIdentifier("${waiting.environmentId}/${approval.requestId}/$approves")
  }
}

@Composable
private fun AskScreen(
  model: AskModel,
  about: String,
  onSay: (asked: String) -> Unit,
  onDone: () -> Unit
) {
  when (val state = model.state) {
    AskState.Loading -> ScrollingColumn { Announced(stringResource(R.string.loading)) }
    AskState.Sending -> {
      KeepAwake()
      ScrollingColumn { Announced(stringResource(R.string.sending)) }
    }
    is AskState.Failed -> Notice(state.problem, R.string.try_again, model::retry)
    is AskState.Open -> key(state) {
      when (val ask = state.ask) {
        is Approval -> Request(about, ask, state.refusal) { model.send(Answer(ask, it)) }
        is Questions -> QuestionScreen(model, about, state, ask, onSay)
      }
    }
    is AskState.Unsure ->
      Notice(state.problem, R.string.try_again) { model.send(state.answer) }
    is AskState.Answered ->
      Notice(state.done, R.string.done, onDone)
    is AskState.Closed -> Notice(state.text, R.string.done, onDone)
  }
}

/**
 * The buttons come after all that is approved, so that nobody approves what they did not pass.
 * Tight, so that both show without scrolling below a short command.
 */
@Composable
private fun Request(
  about: String,
  approval: Approval,
  refusal: String?,
  answer: (approves: Boolean) -> Unit
) {
  ScrollingColumn(edge = 26.dp, gap = 4.dp) {
    refusal?.let { Announced(stringResource(R.string.send_answered, it)) }
    Detail(about)
    Text(
      stringResource(titleOf(approval)),
      style = MaterialTheme.typography.titleMedium,
      textAlign = TextAlign.Center
    )
    if (approval.text == null) Detail(stringResource(questionOf(approval)))
    approval.app?.let { Detail(it) }
    Text(
      approval.text ?: stringResource(R.string.approval_unreadable),
      modifier = Modifier
        .fillMaxWidth()
        .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(12.dp))
        .padding(horizontal = 10.dp, vertical = 6.dp),
      fontFamily = FontFamily.Monospace.takeIf { approval.text != null },
      style = MaterialTheme.typography.bodySmall
    )
    approval.remarks.forEach { Detail(it) }
    if (!approval.canApprove && !approval.canDecline) {
      Detail(stringResource(R.string.approval_elsewhere))
    }
    if (approval.canApprove && approval.canDecline) {
      // Without words, because those of some languages do not fit beside each other, and in the
      // order of Wear's own dialogs, so that a habitual tap to dismiss does not approve.
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        IconButton(
          onClick = { answer(false) },
          colors = IconButtonDefaults.filledTonalIconButtonColors(
            contentColor = MaterialTheme.colorScheme.onSurface
          )
        ) {
          Icon(painterResource(R.drawable.ic_cross), stringResource(R.string.decline))
        }
        IconButton(
          onClick = { answer(true) },
          colors = IconButtonDefaults.filledIconButtonColors()
        ) {
          Icon(painterResource(R.drawable.ic_check), stringResource(R.string.approve))
        }
      }
    } else if (approval.canApprove) {
      Button(onClick = { answer(true) }) { Text(stringResource(R.string.approve)) }
    } else if (approval.canDecline) {
      // A cross alone would look like Close.
      FilledTonalButton(onClick = { answer(false) }) { Text(stringResource(R.string.decline)) }
    }
    // Not needed to decide, so it may stay below the edge of a small screen.
    approval.override?.let { cause ->
      val isRule = cause == "ask_rule"
      Detail(stringResource(if (isRule) R.string.asked_by_rule else R.string.asked_by_check))
    }
  }
}

@Composable
internal fun Centred(text: Int) {
  Text(stringResource(text), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
}

/** Asks only about what the watch can show. */
internal fun titleOf(approval: Approval) =
  if (approval.text == null) R.string.needs_approval else questionOf(approval)

internal fun questionOf(approval: Approval) = when {
  approval.isPushHooks -> R.string.approve_hooks
  approval.kind == "command" -> R.string.approve_command
  approval.kind == "file-read" -> R.string.approve_read
  approval.kind == "file-change" -> R.string.approve_change
  approval.kind == "mcp-elicitation" -> R.string.approve_tool
  else -> R.string.approve_other
}
