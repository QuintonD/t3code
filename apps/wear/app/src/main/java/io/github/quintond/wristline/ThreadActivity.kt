package io.github.quintond.wristline

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import java.io.File
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** About a minute of reading. The rest is for a bigger screen. */
private const val SHOWN_LENGTH = 700

/** Shows what an agent said last, and takes a spoken reply. */
class ThreadActivity : ComponentActivity() {
  private val model by viewModels<ThreadModel> {
    val environmentId = intent.getStringExtra(ENVIRONMENT)!!
    val threadId = intent.getStringExtra(THREAD)!!
    val unsent = intent.getStringExtra(UNSENT)?.let(::File)
    // Android can open this again hours later, when the reply may no longer be wanted.
    val asksToSend = isNew && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
    viewModelFactory {
      initializer { ThreadModel(application, environmentId, threadId, unsent, asksToSend) }
    }
  }

  private val say = registerForActivityResult(StartActivityForResult()) { result ->
    result.data?.run {
      model.hearing.hear(
        getStringExtra(SayActivity.ASKED)!!,
        File(getStringExtra(SayActivity.RECORDING)!!)
      )
    }
  }

  private val question = NotifyQuestion(this) { model.follow() }

  private var isNew = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    isNew = savedInstanceState == null
    val place = placeOf(this, intent.getStringExtra(ENVIRONMENT)!!, intent.getStringExtra(PROJECT))
    val subject = Subject(intent.getStringExtra(TITLE)!!, place)
    setContent {
      if (model.state == ThreadState.Sending) LaunchedEffect(Unit) { question.ask() }
      WristlineTheme {
        if (model.state == ThreadState.Sent) {
          Sent(question, onDone = ::finish)
        } else {
          ThreadScreen(
            model,
            subject,
            onAsk = {
              model.onRead()
              startActivity(AskActivity.intent(this, waitingFor(it), it.requestId))
            },
            onSay = ::listen,
            onDone = ::finish
          )
        }
      }
    }
    if (savedInstanceState == null && wasAskedToListen()) listen()
    // Made here, because snapshotFlow may only read and making it writes.
    val model = model
    lifecycleScope.launch { snapshotFlow { model.state }.drop(1).collect { closeIfSent() } }
  }

  override fun onStart() {
    super.onStart()
    model.onScreen(true)
  }

  override fun onStop() {
    super.onStop()
    if (!isChangingConfigurations) model.onScreen(false)
    closeIfSent()
  }

  /** For Done and Back, but not when Android removes this screen for that of a notification. */
  override fun finish() {
    model.onRead()
    super.finish()
  }

  /** Left open, it would still say "Sent" or "Sent before" when the user comes back for the answer. */
  private fun closeIfSent() {
    val isLeft = !question.isOpen && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    val isDone = model.state == ThreadState.Sent || model.state == ThreadState.Gone
    if (isDone && isLeft && !isChangingConfigurations) finish()
  }

  private fun waitingFor(ask: Ask) = Waiting(
    intent.getStringExtra(ENVIRONMENT)!!,
    ask.threadId,
    ask.requestId,
    intent.getStringExtra(TITLE)!!,
    intent.getStringExtra(PROJECT),
    isQuestion = ask is Questions,
    isElsewhere = false,
    since = null
  )

  private fun listen() {
    model.onRead()
    val replyTo = ReplyTo(
      intent.getStringExtra(ENVIRONMENT)!!,
      intent.getStringExtra(THREAD)!!,
      intent.getStringExtra(TITLE)!!,
      intent.getStringExtra(PROJECT)
    )
    say.launch(SayActivity.intent(this, REPLY, replyTo))
  }

  /** The microphone must not start behind a lock, or when this is found among the recent screens. */
  private fun wasAskedToListen() = intent.getBooleanExtra(SAYS, false) &&
    intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 &&
    !getSystemService(KeyguardManager::class.java).isDeviceLocked

  internal companion object {
    private const val ENVIRONMENT = "environment"
    private const val THREAD = "thread"
    private const val TITLE = "title"
    private const val PROJECT = "project"
    private const val SAYS = "says"
    private const val REPLY = "reply"
    private const val UNSENT = "unsent"

    fun intent(context: Context, working: Working): Intent =
      intent(context, working.environmentId, working.threadId, working.title, working.project)

    /** It opens already listening if the user [says] something at once. */
    fun intent(context: Context, ended: Ended, says: Boolean): Intent =
      intent(context, ended.environmentId, ended.threadId, ended.title, ended.project)
        .putExtra(SAYS, says)
        // Android ignores extras when it compares intents. For one that it has seen it would only
        // bring the app forward, with whatever thread was open last.
        .setIdentifier("${ended.environmentId}/${ended.threadId}/${ended.runId}/$says")

    /** Goes on with the [unsent] recording of a reply. */
    fun intent(context: Context, replyTo: ReplyTo, unsent: File): Intent =
      intent(context, replyTo.environmentId, replyTo.threadId, replyTo.title, replyTo.project)
        .putExtra(UNSENT, unsent.path)

    private fun intent(
      context: Context,
      environmentId: String,
      threadId: String,
      title: String,
      project: String?
    ) = Intent(context, ThreadActivity::class.java)
      .putExtra(ENVIRONMENT, environmentId)
      .putExtra(THREAD, threadId)
      .putExtra(TITLE, title)
      .putExtra(PROJECT, project)
  }
}

/** What the user speaks to. The [place] tells it from another thread with the same [title]. */
private class Subject(val title: String, val place: String?) {
  override fun toString() = listOfNotNull(title, place).joinToString("\n")
}

@Composable
private fun ThreadScreen(
  model: ThreadModel,
  subject: Subject,
  onAsk: (Ask) -> Unit,
  onSay: () -> Unit,
  onDone: () -> Unit
) {
  val spoken = model.hearing.spoken
  if (spoken != null) {
    SpokenWords(model.hearing, spoken, "$subject", R.string.send, model::send)
    return
  }
  when (val state = model.state) {
    ThreadState.Loading -> ScrollingColumn { Announced(stringResource(R.string.loading)) }
    ThreadState.Sending -> {
      KeepAwake()
      ScrollingColumn { Announced(stringResource(R.string.sending)) }
    }
    is ThreadState.Failed -> Notice(state.problem, R.string.try_again, model::load)
    is ThreadState.Held -> ScrollingColumn(subject = state.ask.requestId) {
      Announced(stringResource(R.string.reply_held))
      OpenAsk(state.ask, onAsk)
      FilledTonalButton(
        onClick = { model.send(state.message) },
        modifier = Modifier.fillMaxWidth()
      ) { Centred(R.string.send) }
    }
    is ThreadState.Unsure -> Notice(state.problem, R.string.try_again) { model.send(state) }
    ThreadState.Gone -> Notice(R.string.send_gone, R.string.done, onDone)
    // Shown by Sent, which needs the question about alerts and nothing of the thread.
    ThreadState.Sent -> Unit
    is ThreadState.Open -> OpenThread(subject, state, onAsk, onSay)
  }
}

@Composable
private fun Sent(question: NotifyQuestion, onDone: () -> Unit) = ScrollingColumn {
  Announced(stringResource(R.string.sent))
  Button(onClick = onDone) { Text(stringResource(R.string.done)) }
  FollowButton(question)
}

@Composable
private fun OpenThread(
  subject: Subject,
  state: ThreadState.Open,
  onAsk: (Ask) -> Unit,
  onSay: () -> Unit
) = ScrollingColumn(subject = state.glance.ask?.requestId) {
  val glance = state.glance
  state.refusal?.let { Announced(stringResource(R.string.send_answered, it)) }
  Text(subject.title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
  subject.place?.let { Detail(it) }
  when (glance.status) {
    in BUSY -> Detail(stringResource(R.string.working))
    "failed" -> Detail(stringResource(R.string.ended_failed, "").trim())
  }
  val words = drawn(plain(glance.words.orEmpty())).shortened(SHOWN_LENGTH)
  val none = if (glance.words.isNullOrBlank()) R.string.no_words_yet else R.string.only_code
  Text(
    words.ifEmpty { stringResource(none) },
    modifier = Modifier.fillMaxWidth(),
    style = MaterialTheme.typography.bodyMedium
  )
  if (glance.ask != null) {
    OpenAsk(glance.ask, onAsk)
  } else {
    Button(onClick = onSay, modifier = Modifier.fillMaxWidth()) { Centred(R.string.reply) }
  }
}

@Composable
private fun OpenAsk(ask: Ask, onAsk: (Ask) -> Unit) {
  Button(onClick = { onAsk(ask) }, modifier = Modifier.fillMaxWidth()) {
    Centred(if (ask is Questions) R.string.has_question else R.string.needs_approval)
  }
}
