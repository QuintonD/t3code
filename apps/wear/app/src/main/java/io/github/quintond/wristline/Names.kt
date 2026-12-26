package io.github.quintond.wristline

import android.content.Context
import androidx.core.content.edit

/** What computers are called, kept from when the user picked one for a new thread. */
internal class Names(context: Context) {
  private val saved = context.getSharedPreferences("destination", Context.MODE_PRIVATE)

  fun save(environmentId: String, name: String) = saved.edit {
    putString(KEY + environmentId, name)
  }

  fun forget(environmentId: String) = saved.edit { remove(KEY + environmentId) }

  /** Its address, until its name is known or if another one of [all] has the same. */
  fun of(pairing: Pairing, all: List<Pairing>): String {
    val name = nameOf(pairing)
    val isShared = name != null && all.count { nameOf(it) == name } > 1
    return name.takeUnless { isShared } ?: pairing.address.shown()
  }

  /** The computer of a thread, if this watch knows several. One alone goes without saying. */
  fun of(environmentId: String, all: List<Pairing>): String? =
    all.takeIf { it.size > 1 }?.find { it.environmentId == environmentId }?.let { of(it, all) }

  private fun nameOf(pairing: Pairing) = saved.getString(KEY + pairing.environmentId, null)

  private companion object {
    const val KEY = "name:"
  }
}

/** A thread as the user knows it. */
internal class NamedThread(
  val environmentId: String,
  val threadId: String,
  val title: String,
  val project: String?
)

/** Tells threads with the same title apart: the computer, if there are several, and the [project]. */
internal fun placeOf(context: Context, environmentId: String, project: String?): String? {
  val computer = Names(context).of(environmentId, Pairings(context).all())
  return listOfNotNull(computer, project).joinToString().ifEmpty { null }
}
