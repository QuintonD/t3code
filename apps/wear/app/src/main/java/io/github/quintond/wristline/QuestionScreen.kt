package io.github.quintond.wristline

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.CheckboxButton
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text

/** One question after the other. The last answer sends them all, and Back returns to the one before. */
@Composable
internal fun QuestionScreen(
  model: AskModel,
  about: String,
  open: AskState.Open,
  questions: Questions,
  onSay: (asked: String) -> Unit
) {
  val answers = open.given
  val question = questions.list.getOrNull(answers.size)
  BackHandler(enabled = answers.isNotEmpty()) { open.given = answers.dropLast(1) }
  if (question == null || !questions.canAnswer) {
    ScrollingColumn {
      Detail(about)
      questions.list.forEach { Announced(it.text) }
      Detail(stringResource(R.string.question_elsewhere))
    }
    return
  }
  val isLast = answers.size == questions.list.lastIndex
  val onNext = { answer: Given? ->
    open.given = answers + answer
    if (isLast) model.send(Answer(questions, open.given))
  }
  val asked = "${questions.requestId} ${question.id}"
  val spoken = model.hearing.spoken?.takeIf { it.asked == asked }
  if (spoken != null) {
    val send = if (isLast) R.string.send else R.string.next
    SpokenWords(model.hearing, spoken, question.text, send) { words, recording ->
      onNext(Given(words, recording))
    }
    return
  }
  key(question) {
    ScrollingColumn {
      open.refusal?.let { Announced(stringResource(R.string.send_answered, it)) }
      Detail(about)
      if (questions.list.size > 1) Detail("${answers.size + 1}/${questions.list.size}")
      Announced(question.text)
      if (question.takesSeveral) {
        Several(question, isLast, onNext)
      } else {
        for (choice in question.choices) {
          FilledTonalButton(
            onClick = { onNext(question.answer(listOf(choice))?.let(::Given)) },
            modifier = Modifier.fillMaxWidth()
          ) { Label(choice) }
        }
      }
      if (question.takesWords) {
        Button(onClick = { onSay(asked) }, modifier = Modifier.fillMaxWidth()) {
          Centred(R.string.say_answer)
        }
      }
      if (question.canSkip) {
        FilledTonalButton(onClick = { onNext(null) }, modifier = Modifier.fillMaxWidth()) {
          Centred(R.string.skip)
        }
      }
    }
  }
}

@Composable
private fun Several(question: Question, isLast: Boolean, onNext: (Given?) -> Unit) {
  var picked by remember { mutableStateOf(emptyList<Choice>()) }
  for (choice in question.choices) {
    CheckboxButton(
      checked = choice in picked,
      onCheckedChange = { picked = if (it) picked + choice else picked - choice },
      modifier = Modifier.fillMaxWidth()
    ) { Label(choice) }
  }
  val answer = question.answer(picked)
  Button(
    onClick = { onNext(answer?.let(::Given)) },
    modifier = Modifier.fillMaxWidth(),
    enabled = answer != null
  ) { Centred(if (isLast) R.string.send else R.string.next) }
}

@Composable
private fun Label(choice: Choice) {
  Column(Modifier.fillMaxWidth()) {
    Text(choice.label, textAlign = TextAlign.Start)
    choice.detail?.let {
      Text(
        it,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall
      )
    }
  }
}
