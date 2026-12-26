package io.github.quintond.wristline

import android.app.NotificationManager
import android.content.Context
import androidx.core.content.edit
import java.io.File
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the watch keeps must not come back once it is removed, nor keep the app from starting. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StorageTest {
  private val app = RuntimeEnvironment.getApplication()
  private val choices = app.getSharedPreferences("destination", Context.MODE_PRIVATE)
  private val untold = app.getSharedPreferences("untold", Context.MODE_PRIVATE)
  private val environment = FakeEnvironment(prompt = "")
  private val home = known("home")
  private val work = known("work")

  @After fun stop() = environment.stop()

  @Test fun nothingOfARemovedComputerIsLeft() {
    assertTrue(removePairing(app, work))
    assertEquals(listOf(home), Pairings(app).all())
    assertEquals(setOf("home/$THREAD/$REQUEST", "http://home.test"), noticed())
    assertEquals(setOf("name:home", "project:home"), choices.all.keys)
    assertEquals(setOf("home"), untold.all.keys)
  }

  /** Its sign-in would be back on the watch without a word. */
  @Test fun aClientStillAtWorkDoesNotUndoARemoval() {
    environment.start(app)
    val pairings = Pairings(app)
    val expired = pairings.all().single { it.environmentId == ENVIRONMENT }.copy(token = EXPIRED)
    pairings.save(expired)
    pairings.client(ENVIRONMENT).projects()
    assertTrue(expired.copy(token = "renewed") in pairings.all())

    pairings.save(expired)
    val client = pairings.client(ENVIRONMENT)
    pairings.remove(ENVIRONMENT)
    client.projects()
    assertEquals(listOf(home, work), pairings.all())
  }

  @Test fun aComputerThatCouldNotBeRemovedIsStillThere() {
    // In the place of the file that is written first, it makes every save fail as a full disk does.
    assertTrue(File(app.noBackupFilesDir, "part").mkdirs())
    val chosen = choices.all.keys.toSet()
    val told = noticed()
    assertFalse(removePairing(app, work))
    assertEquals(listOf(home, work), Pairings(app).all())
    assertEquals(told, noticed())
    assertEquals(chosen, choices.all.keys)
  }

  /** Otherwise the app would end at every start from then on. */
  @Test fun aMarkOfASendThatNobodyCanReadIsDropped() {
    val marks = app.getSharedPreferences("under_way", Context.MODE_PRIVATE)
    marks.edit { putString("empty", "{}").putString("words", "no JSON").putInt("number", 1) }
    val told = noticed()
    UnderWay(app).tellCutOff()
    assertTrue(marks.all.isEmpty())
    assertEquals(told, noticed())
  }

  /** A paired computer with everything that the watch keeps of one. */
  private fun known(id: String): Pairing {
    val pairing = Pairing("http://$id.test/".toHttpUrl(), id, "token")
    Pairings(app).save(pairing)
    Names(app).save(id, "Computer")
    choices.edit { putString("project:$id", "p").putString("environment", id) }
    untold.edit { putStringSet(id, setOf(THREAD)) }
    val notices = Notices(app)
    notices.showAway(pairing.address.shown())
    val subject = NamedThread(id, THREAD, title = "Migrate", project = null)
    notices.showUnsent(Outgoing.Reply(subject, REQUEST), "No answer")
    return pairing
  }

  private fun noticed() = app.getSystemService(NotificationManager::class.java)
    .activeNotifications.map { it.tag }.toSet()
}
