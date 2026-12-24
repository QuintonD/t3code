package io.github.quintond.wristline

import org.json.JSONArray
import org.json.JSONObject

/** One choice of a [Question]. [value] is what the agent gets. */
internal class Choice(saved: JSONObject) {
  private val name = saved.getString("label")
  val label = drawn(name)
  val detail = saved.text("description")?.takeIf { it != name }?.let(::drawn)
  val value = saved.text("value") ?: name.trim()

  /** A sketch or code that tells the choices apart. It needs a wider screen. */
  val hasPreview = !saved.text("preview").isNullOrBlank()
}

/** Follows the same rules as `resolvePendingUserInputAnswer` in packages/client-runtime. */
internal class Question(saved: JSONObject) {
  val id: String = saved.getString("id")
  val text = drawn(saved.getString("question"))
  val choices = saved.getJSONArray("options").objects().map(::Choice)
  val takesSeveral = saved.optBoolean("multiSelect")
  private val required = if (saved.isNull("required")) null else saved.optBoolean("required")
  private val atLeast = saved.optInt("minSelections", 1)

  /** It can be left without an answer. Leaving one with several choices is an answer: none. */
  val canSkip = !takesSeveral && required == false

  /**
   * Words cannot stand in for choices that have to be made, and would replace a proposed text that
   * this watch does not show.
   */
  val takesWords = (saved.isNull("allowCustomAnswer") || saved.optBoolean("allowCustomAnswer")) &&
    !(takesSeveral && required == true && !saved.isNull("minSelections")) &&
    saved.isNull("initialAnswer")
  val canAnswer = (choices.isNotEmpty() || canSkip || takesWords) &&
    choices.none(Choice::hasPreview)

  /** Returns nothing while more has to be picked. */
  fun answer(picked: List<Choice>): Any? = when {
    !takesSeveral -> picked.firstOrNull()?.value
    picked.isEmpty() -> if (required == true) null else JSONArray()
    picked.size < atLeast -> null
    else -> JSONArray(picked.map(Choice::value))
  }
}

/** Questions that an agent asked together. They are answered in one go. */
internal class Questions(threadId: String, request: JSONObject, questions: List<JSONObject>) :
  Ask(threadId, request) {
  val list = questions.map(::Question)
  val canAnswer = list.isNotEmpty() && list.all(Question::canAnswer)

  /** Names one question of all that were ever asked. */
  fun keyOf(question: Question) = "$requestId ${question.id}"

  companion object {
    /** The request of a [key]. Its ID never holds a space. */
    fun requestOf(key: String) = key.substringBefore(' ')
  }
}
