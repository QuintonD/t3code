package io.github.quintond.wristline

import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import org.junit.After
import org.junit.Assert.assertEquals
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
    val waiting = Waiting(
      ENVIRONMENT,
      THREAD,
      REQUEST,
      title = "Migrate",
      project = null,
      isQuestion = false,
      isElsewhere = false,
      since = null
    )
    Robolectric.buildActivity(AskActivity::class.java, AskActivity.intent(app, waiting)).setup()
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

  private fun rest() = rule.mainClock.advanceTimeBy(1_000)

  private fun tap(at: Offset) {
    rule.onRoot().performTouchInput { click(at) }
    rule.waitForIdle()
  }

  private fun centreOf(text: Int) =
    rule.onNodeWithText(app.getString(text)).fetchSemanticsNode().boundsInRoot.center

  private fun await(text: Int) = rule.waitUntil(20_000) {
    shadowOf(Looper.getMainLooper()).idle()
    isShown(text)
  }

  private fun isShown(text: Int) =
    rule.onAllNodesWithText(app.getString(text)).fetchSemanticsNodes().isNotEmpty()
}
