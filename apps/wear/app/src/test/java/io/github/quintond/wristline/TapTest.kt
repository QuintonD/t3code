package io.github.quintond.wristline

import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** By touch, because no model can tell for which screen a tap was meant. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w192dp-h192dp-round-watch-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TapTest {
  @get:Rule val rule = createEmptyComposeRule()
  private val app = RuntimeEnvironment.getApplication()
  private val environment = FakeEnvironment("pnpm db:migrate")

  @Before fun start() = environment.start(app)

  @After fun stop() = environment.stop()

  /** Approve comes to lie where "Try again" was. */
  @Test fun onlyATapAfterAMomentApprovesWhatTryAgainBrought() {
    environment.hidesThreads = true
    Robolectric.buildActivity(AskActivity::class.java, AskActivity.intent(app, waiting())).setup()
    await(R.string.try_again)
    environment.hidesThreads = false
    rest()
    tap(centreOf(R.string.try_again))
    await(R.string.approve)

    val approve = centreOf(R.string.approve)
    repeat(3) {
      rule.mainClock.advanceTimeBy(600)
      tap(approve)
      // An approval would leave this screen at once, and reach the environment only later.
      assertTrue(isShown(R.string.approve))
    }

    rest()
    tap(approve)
    await(R.string.approved)
    assertEquals("accept", environment.commands.single().getString("decision"))
  }

  /** The two have no words on them, and stand side by side. */
  @Test fun theCrossDeclines() {
    Robolectric.buildActivity(AskActivity::class.java, AskActivity.intent(app, waiting())).setup()
    await(R.string.decline)
    rest()
    tap(centreOf(R.string.decline))
    await(R.string.declined)
    assertEquals("decline", environment.commands.single().getString("decision"))
  }

  /** The request was left open, or lay below another screen, and nobody has looked at it since. */
  @Test fun onlyATapAfterAMomentCountsWhenTheScreenComesBack() {
    val screen =
      Robolectric.buildActivity(AskActivity::class.java, AskActivity.intent(app, waiting())).setup()
    await(R.string.approve)
    val approve = centreOf(R.string.approve)
    val returns = listOf(
      { screen.pause().resume() },
      // An always-on display that dozes leaves the screen resumed.
      {
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        rest()
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
      }
    )
    for (comeBack in returns) {
      rest()
      comeBack()
      shadowOf(Looper.getMainLooper()).idle()
      rule.mainClock.advanceTimeBy(600)
      // It ends when the moment is over, but what counts is when it began.
      rule.onRoot().performTouchInput { down(approve) }
      rest()
      rule.onRoot().performTouchInput { up() }
      rule.waitForIdle()
      assertTrue(isShown(R.string.approve))
    }

    rest()
    tap(approve)
    await(R.string.approved)
  }

  /** The touch that wakes the display can arrive before the news that it is on. */
  @Test fun noTapApprovesWhileTheDisplayDozes() {
    val display = shadowOf(app.getSystemService(PowerManager::class.java))
    display.turnScreenOn(false)
    Robolectric.buildActivity(AskActivity::class.java, AskActivity.intent(app, waiting())).setup()
    await(R.string.approve)
    val approve = centreOf(R.string.approve)
    rest()
    tap(approve)
    assertTrue("opened while it dozed", isShown(R.string.approve))

    for (isOn in listOf(true, false)) {
      display.turnScreenOn(isOn)
      shadowOf(Looper.getMainLooper()).idle()
      rest()
    }
    tap(approve)
    assertTrue("dozed later", isShown(R.string.approve))

    display.turnScreenOn(true)
    shadowOf(Looper.getMainLooper()).idle()
    rest()
    tap(approve)
    await(R.string.approved)
  }

  /** The second tap on Done would switch the microphone on. */
  @Test fun aTapRightAfterComingHomeOpensNothing() {
    val home = Robolectric.buildActivity(MainActivity::class.java).setup()
    // Android may have ended home while another screen lay above it.
    val returns = listOf({ home.pause().resume() }, { home.recreate() })
    for (comeBack in returns) {
      rest()
      comeBack()
      shadowOf(Looper.getMainLooper()).idle()
      rule.mainClock.advanceTimeBy(600)
      tap(centreOf(R.string.dictate))
      assertNull(shadowOf(app).nextStartedActivity)
    }

    rest()
    tap(centreOf(R.string.dictate))
    assertNotNull(shadowOf(app).nextStartedActivity)
    home.pause().stop().destroy()
  }

  private fun waiting() = Waiting(
    ENVIRONMENT,
    THREAD,
    REQUEST,
    title = "Migrate",
    project = null,
    isQuestion = false,
    isElsewhere = false,
    since = null
  )

  private fun rest() = rule.mainClock.advanceTimeBy(1_000)

  private fun tap(at: Offset) {
    rule.onRoot().performTouchInput { click(at) }
    rule.waitForIdle()
  }

  private fun centreOf(text: Int) =
    rule.onNode(named(text)).fetchSemanticsNode().boundsInRoot.center

  private fun await(text: Int) = rule.waitUntil(20_000) {
    shadowOf(Looper.getMainLooper()).idle()
    isShown(text)
  }

  private fun isShown(text: Int) =
    rule.onAllNodes(named(text)).fetchSemanticsNodes().isNotEmpty()

  /** Some buttons show an icon in place of the word. */
  private fun named(text: Int) =
    app.getString(text).let { hasText(it) or hasContentDescription(it) }
}
