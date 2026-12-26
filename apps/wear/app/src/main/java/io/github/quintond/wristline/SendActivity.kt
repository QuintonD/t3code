package io.github.quintond.wristline

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import java.io.File
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** Asks where a recording goes, then starts a thread with what it says. */
class SendActivity : ComponentActivity() {
  private val model by viewModels<SendModel> {
    val recording = File(intent.getStringExtra(RECORDING)!!)
    viewModelFactory { initializer { SendModel.of(application, recording) } }
  }

  private val question = NotifyQuestion(this) { model.follow() }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent {
      if (model.state is SendState.Working) LaunchedEffect(Unit) { question.ask() }
      WristlineTheme {
        SendScreen(
          model,
          question,
          onDone = ::finish,
          onPair = {
            model.onRead()
            startActivity(Intent(this, PairActivity::class.java))
          },
          onReply = {
            startActivity(
              if (it.asked == null) {
                ThreadActivity.intent(this, it, model.recording)
              } else {
                AskActivity.intent(this, it, it.asked, model.recording)
              }
            )
            finish()
          }
        )
      }
    }
    // Made here, because snapshotFlow may only read and making it writes.
    val model = model
    // Sending goes on while the screen is left. One that opens on a finished recording must stay.
    lifecycleScope.launch { snapshotFlow { model.state }.drop(1).collect { closeIfDone() } }
  }

  /** Another recording, from its notification. */
  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    if (intent.getStringExtra(RECORDING) == model.recording.path) return
    super.finish()
    startActivity(intent)
  }

  override fun onResume() {
    super.onResume()
    // Not in onStart, which comes before a new intent: this one's failure is not seen then.
    model.onScreen(true)
    model.lookForPairings()
  }

  override fun onStop() {
    super.onStop()
    if (!isChangingConfigurations) model.onScreen(false)
    closeIfDone()
  }

  /** For Done and Back, but not when a notification brings another recording. */
  override fun finish() {
    model.onRead()
    super.finish()
  }

  /** Left open, it would lie below the next recording and look like that one's end. */
  private fun closeIfDone() {
    val isDone = when (model.state) {
      SendState.Started, SendState.Gone, SendState.Elsewhere -> true
      else -> false
    }
    val isLeft = !question.isOpen && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    if (isDone && isLeft && !isChangingConfigurations) finish()
  }

  companion object {
    private const val RECORDING = "recording"

    fun intent(context: Context, recording: File): Intent =
      Intent(context, SendActivity::class.java)
        .putExtra(RECORDING, recording.path)
        // Android ignores extras when it compares intents, and would open another recording.
        .setIdentifier(recording.name)
  }
}

@Composable
private fun SendScreen(
  model: SendModel,
  question: NotifyQuestion,
  onDone: () -> Unit,
  onPair: () -> Unit,
  onReply: (ReplyTo) -> Unit
) {
  val state = model.state
  val isAside = state is SendState.PickEnvironment || state is SendState.PickProject ||
    state is SendState.Delete
  BackHandler(enabled = isAside, onBack = model::goBack)
  when (state) {
    is SendState.Reply -> Reply(model, state.to) { onReply(state.to) }
    is SendState.Choose -> key(state) {
      if (model.environments.isEmpty()) {
        Notice(R.string.pair_first, R.string.pair_a_computer, onPair)
      } else {
        Choose(model, state.problem)
      }
    }
    SendState.PickEnvironment -> Picker(R.string.environment, model.environments, model::nameOf) {
      model.choose(it, asksProject = true)
    }
    SendState.PickProject -> {
      val projects = (model.offer as? Offer.Ready)?.projects?.list.orEmpty()
      Picker(R.string.project, projects, Project::title) { model.choose(it) }
    }
    SendState.Delete -> DeleteQuestion(model, onDone)
    is SendState.Working -> {
      KeepAwake()
      ScrollingColumn { Announced(stringResource(state.step)) }
    }
    is SendState.Unsure -> ScrollingColumn {
      Announced(stringResource(state.problem, state.answer.orEmpty()))
      Button(onClick = model::sendAgain) { Text(stringResource(R.string.try_again)) }
      Detail(stringResource(R.string.start_over_warning))
      FilledTonalButton(onClick = model::startOver) { Text(stringResource(R.string.start_over)) }
    }
    SendState.Started -> Done(R.string.send_started, model.recording, onDone) {
      FollowButton(question)
    }
    SendState.Elsewhere -> Notice(R.string.send_elsewhere, R.string.done, onDone)
    SendState.Gone -> Done(R.string.send_gone, model.recording, onDone)
  }
}

@Composable
private fun Done(
  text: Int,
  recording: File,
  onDone: () -> Unit,
  more: @Composable () -> Unit = {}
) = ScrollingColumn {
  Announced(stringResource(text))
  Detail(recordedAt(recording))
  Button(onClick = onDone) { Text(stringResource(R.string.done)) }
  more()
}

@Composable
private fun Reply(model: SendModel, to: ReplyTo, onReply: () -> Unit) =
  ScrollingColumn(edge = 26.dp, gap = 4.dp, subject = to) {
    Text(to.title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    placeOf(LocalContext.current, to.environmentId, to.project)?.let { Detail(it) }
    if (to.sent != null) Announced(stringResource(R.string.reply_unconfirmed))
    Button(onClick = onReply, modifier = Modifier.fillMaxWidth()) { Centred(to.label) }
    Detail(recordedAt(model.recording))
    FilledTonalButton(onClick = model::useForThread, modifier = Modifier.fillMaxWidth()) {
      Centred(R.string.start_thread_instead)
    }
    DeleteRecording(model)
  }

@Composable
private fun DeleteQuestion(model: SendModel, onDone: () -> Unit) = ScrollingColumn {
  Announced(stringResource(R.string.delete_question))
  Button(
    onClick = {
      model.delete()
      // Unless it now says why it could not.
      if (model.state == SendState.Delete) onDone()
    }
  ) { Text(stringResource(R.string.delete)) }
  FilledTonalButton(onClick = model::goBack) { Text(stringResource(R.string.cancel)) }
}

@Composable
private fun DeleteRecording(model: SendModel) {
  FilledTonalButton(onClick = { model.show(SendState.Delete) }) {
    Text(stringResource(R.string.delete_recording), textAlign = TextAlign.Center)
  }
}

/** Tight, so that the smallest round screen shows both choices and the button without scrolling. */
@Composable
private fun Choose(model: SendModel, problem: Int?) = ScrollingColumn(
  edge = 26.dp,
  gap = 4.dp,
  subject = model.offer
) {
  if (problem != null) Announced(stringResource(problem))
  val several = model.environments.size > 1
  Choice(
    R.string.environment,
    model.environment?.let(model::nameOf).orEmpty(),
    onClick = { model.show(SendState.PickEnvironment) }.takeIf { several }
  )
  when (val offer = model.offer) {
    Offer.Loading -> Announced(stringResource(R.string.loading))
    is Offer.Failed -> {
      Announced(stringResource(offer.problem))
      Button(onClick = { model.environment?.let(model::choose) }) {
        Text(stringResource(R.string.try_again))
      }
    }
    is Offer.Ready -> Ready(model, offer.projects)
  }
  Detail(recordedAt(model.recording))
  DeleteRecording(model)
}

@Composable
private fun Ready(model: SendModel, projects: Projects) {
  val project = model.project
  if (project == null) {
    Announced(stringResource(R.string.no_projects))
    return
  }
  // Said here, because a thread in the folder can touch files that someone is working on.
  Choice(
    if (projects.usesWorktree(project)) R.string.new_worktree else R.string.project_folder,
    project.title,
    onClick = { model.show(SendState.PickProject) }.takeIf { projects.list.size > 1 }
  )
  Button(onClick = model::start, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
    Text(
      stringResource(R.string.start_thread),
      modifier = Modifier.fillMaxWidth(),
      textAlign = TextAlign.Center
    )
  }
}

/** What is chosen now. Without [onClick] there is nothing else to choose. */
@Composable
private fun Choice(label: Int, value: String, onClick: (() -> Unit)?) {
  FilledTonalButton(
    onClick = onClick ?: {},
    modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp),
    enabled = onClick != null,
    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
  ) {
    Column {
      Text(
        stringResource(label),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        overflow = TextOverflow.Ellipsis,
        maxLines = 1,
        style = MaterialTheme.typography.labelSmall
      )
      Text(
        value,
        color = MaterialTheme.colorScheme.onSurface,
        overflow = TextOverflow.Ellipsis,
        maxLines = 1,
        style = MaterialTheme.typography.titleSmall
      )
    }
  }
}

@Composable
internal fun <T : Any> Picker(
  title: Int,
  all: List<T>,
  name: (T) -> String,
  maxLines: Int = 2,
  pick: (T) -> Unit
) {
  val list = rememberTransformingLazyColumnState()
  ScreenScaffold(scrollState = list) { padding ->
    TransformingLazyColumn(Modifier.withoutHastyTaps(), state = list, contentPadding = padding) {
      item { Announced(stringResource(title)) }
      items(all) {
        FilledTonalButton(onClick = { pick(it) }, modifier = Modifier.fillMaxWidth()) {
          Text(name(it), overflow = TextOverflow.Ellipsis, maxLines = maxLines)
        }
      }
    }
  }
}

@Composable
internal fun Notice(text: Int, action: Int, onAction: () -> Unit) = ScrollingColumn {
  Announced(stringResource(text))
  Button(onClick = onAction) { Text(stringResource(action), textAlign = TextAlign.Center) }
}

@Composable
internal fun Detail(text: String) {
  Text(
    text,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.bodySmall,
    textAlign = TextAlign.Center
  )
}

/** Asleep, the watch would lose its connection halfway. */
@Composable
internal fun KeepAwake() {
  val view = LocalView.current
  DisposableEffect(view) {
    view.keepScreenOn = true
    onDispose { view.keepScreenOn = false }
  }
}

/** Tells recordings apart, because their words are known only once they are sent. */
@Composable
internal fun recordedAt(recording: File) = recordedAt(LocalContext.current, recording)

internal fun recordedAt(context: Context, recording: File) = context.getString(
  R.string.recorded_at,
  DateUtils.formatDateTime(
    context,
    recording.nameWithoutExtension.toLong(),
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL
  )
)
