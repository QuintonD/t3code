package io.github.quintond.wristline

import android.content.Context
import androidx.core.content.edit
import java.io.File
import org.json.JSONException
import org.json.JSONObject

/**
 * What is being sent, kept on disk: when Android ends the app meanwhile, nothing else would know of
 * it, and the user would take it for done. Only for the main thread.
 */
internal class UnderWay(private val context: Context) {
  private val kept = context.getSharedPreferences("under_way", Context.MODE_PRIVATE)

  /** Returns the mark to [end] it with. The same can be sent twice at a time, each with its own. */
  fun begin(outgoing: Outgoing): String {
    forget(outgoing)
    val mark = newId()
    begun[mark] = outgoing.id
    kept.edit { putString(mark, "${outgoing.toJson()}") }
    return mark
  }

  fun end(mark: String) {
    begun -= mark
    kept.edit { remove(mark) }
  }

  /** What an earlier process did with it does not matter any more. */
  fun forget(outgoing: Outgoing) {
    for ((mark, left) in cutOff()) if (left.id == outgoing.id) kept.edit { remove(mark) }
  }

  /** Tells what an earlier process of this app did not get to the end of. */
  fun tellCutOff() {
    val notices = Notices(context)
    for ((mark, outgoing) in cutOff()) {
      kept.edit { remove(mark) }
      // One that is gone has arrived.
      if (outgoing.id in begun.values || outgoing.recording?.exists() == false) continue
      notices.showUnsent(outgoing, context.getString(SendModel.cutOff(outgoing.recording)))
    }
  }

  private fun cutOff() = buildMap {
    for ((mark, saved) in kept.all - begun.keys) {
      try {
        put(mark, outgoingOf(JSONObject(saved as String)))
      } catch (_: JSONException) {
        // Left there, one of another version of this app would end every start of it.
        kept.edit { remove(mark) }
      }
    }
  }

  private fun Outgoing.toJson() = when (this) {
    is Outgoing.Message -> JSONObject().put(RECORDING, recording.path)
    is Outgoing.Reply -> JSONObject()
      .put(RECORDING, recording?.path)
      .put(ENVIRONMENT, subject.environmentId)
      .put(THREAD, subject.threadId)
      .put(TITLE, subject.title)
      .put(PROJECT, subject.project)
      .put(REQUEST, requestId)
      .put(APPROVES, approves)
  }

  private fun outgoingOf(json: JSONObject): Outgoing {
    json.text(RECORDING)?.let { return Outgoing.of(File(it)) }
    val subject = NamedThread(
      json.getString(ENVIRONMENT),
      json.getString(THREAD),
      json.getString(TITLE),
      json.text(PROJECT)
    )
    val approves = json.opt(APPROVES) as? Boolean
    return Outgoing.Reply(subject, json.getString(REQUEST), approves = approves)
  }

  private companion object {
    const val RECORDING = "recording"
    const val ENVIRONMENT = "environment"
    const val THREAD = "thread"
    const val TITLE = "title"
    const val PROJECT = "project"
    const val REQUEST = "request"
    const val APPROVES = "approves"

    /** What each mark of this process is for, which tells their end itself. */
    val begun = HashMap<String, String>()
  }
}
