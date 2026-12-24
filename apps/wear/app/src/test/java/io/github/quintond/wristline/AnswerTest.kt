package io.github.quintond.wristline

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import java.io.File
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

private const val PROMPT = "pnpm db:migrate"

/** What may never go wrong: an approval that nobody gave, and words that are lost or sent twice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AnswerTest {
  private val app = RuntimeEnvironment.getApplication()
  private val environment = FakeEnvironment(PROMPT)
  private val subject = NamedThread(ENVIRONMENT, THREAD, title = "Migrate", project = null)

  @Before fun start() = environment.start(app)

  @After fun stop() = environment.stop()

  @Test fun anApprovalAnswersTheRequestThatWasShown() {
    val model = opened()
    model.send(Answer(model.shown(), approves = true))
    await { model.state is AskState.Answered }

    val command = environment.commands.single()
    assertEquals("runtime-request.respond", command.getString("type"))
    assertEquals(THREAD, command.getString("threadId"))
    assertEquals(REQUEST, command.getString("requestId"))
    assertEquals("accept", command.getString("decision"))
  }

  @Test fun aLostAnswerIsSentAgainAsTheSameOne() {
    val model = opened()
    environment.losesAnswers = true
    model.send(Answer(model.shown(), approves = false))
    await { model.state is AskState.Unsure }
    environment.losesAnswers = false
    model.send((model.state as AskState.Unsure).answer)
    await { model.state is AskState.Answered }

    assertEquals(2, environment.commands.size)
    assertEquals(1, environment.commands.map { "$it" }.toSet().size)
    assertEquals("decline", environment.commands.first().getString("decision"))
  }

  @Test fun anAnswerThatComesTooLateIsNotCalledDone() {
    val model = opened()
    environment.isPending = false
    model.send(Answer(model.shown(), approves = true))
    await { model.state != AskState.Sending }

    assertTrue((model.state as AskState.Closed).isRefusal)
  }

  /** The alert stays when the first tap is not confirmed, and the user taps again. */
  @Test fun aSecondTapSaysWhatTheFirstOneDid() {
    for (approves in listOf(true, false)) {
      environment.reopen()
      environment.losesAnswers = true
      val first = asking(Tapped(REQUEST, PROMPT, approves))
      await { first.state is AskState.Unsure }
      environment.losesAnswers = false

      val same = asking(Tapped(REQUEST, PROMPT, approves))
      await { same.state is AskState.Answered }
      val done = if (approves) R.string.approved else R.string.declined
      assertEquals(done, (same.state as AskState.Answered).done)

      val other = asking(Tapped(REQUEST, PROMPT, !approves))
      await { other.state is AskState.Closed }
      val instead = if (approves) R.string.approved_before else R.string.declined_before
      assertEquals(instead, (other.state as AskState.Closed).text)
    }
    assertEquals(2, environment.commands.size)
  }

  /** On two screens, neither of which knows of the other. */
  @Test fun aSecondAnswerSaysWhetherItIsTheOneThatCounted() {
    environment.question = """{"id": "name", "question": "Which name?", "options": []}"""
    val screens = List(3) { AskModel(app, subject) }
    await { screens.all { it.state is AskState.Open } }
    val (first, same, other) = screens
    environment.losesAnswers = true
    first.answer("Red")
    await { first.state is AskState.Unsure }
    environment.losesAnswers = false

    same.answer("Red")
    await { same.state is AskState.Answered }
    other.answer("Blue")
    await { other.state is AskState.Closed }
    assertEquals(R.string.answered_before, (other.state as AskState.Closed).text)
  }

  @Test fun aTapOnANotificationCountsForWhatItShowed() {
    val model = asking(Tapped(REQUEST, PROMPT, approves = true))
    await { model.state is AskState.Answered }

    assertEquals("accept", environment.commands.single().getString("decision"))
  }

  @Test fun aTapOnANotificationDoesNotApproveSomethingElse() {
    val model = asking(Tapped(REQUEST, "pnpm test", approves = true))
    await { model.state is AskState.Open }

    assertEquals(PROMPT, model.shown().text)
    assertTrue(environment.commands.isEmpty())
  }

  @Test fun aTapOnANotificationDoesNotApproveALaterRequestWithTheSameText() {
    val model = asking(Tapped("earlier", PROMPT, approves = true))
    await { model.state is AskState.Closed }

    assertTrue(environment.commands.isEmpty())
  }

  /** Android repeats the intent of a tap when the screen is found among the recent ones. */
  @Test fun aTapCountsOnlyOnce() {
    val again = approving().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
    val model = modelOf(screen(again).setup())
    await { model.state is AskState.Open }

    assertTrue(environment.commands.isEmpty())
  }

  @Test fun aTapDoesNotCountAgainWhenAndroidRebuildsTheScreen() {
    val model = modelOf(screen(approving()).setup(Bundle()))
    await { model.state is AskState.Open }

    assertTrue(environment.commands.isEmpty())
  }

  @Test fun aTapBehindTheLockScreenDoesNotCount() {
    shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(true)
    val model = modelOf(screen(approving()).setup())
    await { model.state is AskState.Open }

    assertTrue(environment.commands.isEmpty())
  }

  @Test fun whatIsTooLongToReadCannotBeApproved() {
    environment.prompt = "x".repeat(2_001)

    assertFalse(opened().shown().canApprove)
  }

  /** Android takes intents for the same that differ only in their extras, and keeps the first. */
  @Test fun approveAndDeclineAreDifferentIntents() {
    val approval = opened().shown()
    val approve = AskActivity.intent(app, waiting(), approval, approves = true)
    val decline = AskActivity.intent(app, waiting(), approval, approves = false)

    assertFalse(approve.filterEquals(decline))
    assertFalse(approve.filterEquals(AskActivity.intent(app, waiting())))
  }

  @Test fun aFinishedAnswerDoesNotStayInFrontOfTheNextRequest() {
    val screen = screen(approving()).setup()
    val model = modelOf(screen)
    await { model.state is AskState.Answered }
    assertFalse(screen.get().isFinishing)
    screen.pause().stop()

    assertTrue(screen.get().isFinishing)
  }

  /** Android removes the screen of one alert when the user opens the next. */
  @Test fun aRefusalThatNobodyReadIsStillTold() {
    environment.isPending = false
    val screen = screen(approving()).setup()
    val model = modelOf(screen)
    await { model.state is AskState.Closed }
    screen.pause().stop().destroy()

    val notices = app.getSystemService(NotificationManager::class.java).activeNotifications
    val extras = notices.single().notification.extras
    assertEquals("Migrate", extras.getString(Notification.EXTRA_TITLE))
    assertEquals(app.getString(R.string.approval_closed), extras.getString(Notification.EXTRA_TEXT))
  }

  @Test fun aRecordingStaysUntilItsThreadIsConfirmed() {
    val recording = File(app.filesDir, "recordings/1766000000000.pcm")
    recording.parentFile!!.mkdirs()
    recording.writeBytes(ByteArray(32_000) { 1 })
    val first = SendModel.of(app, recording)
    await { first.project != null }
    environment.losesAnswers = true
    first.start()
    await { first.state is SendState.Unsure }
    assertTrue(recording.exists())

    // As after Android ended the app.
    environment.losesAnswers = false
    val second = SendModel.of(app, recording)
    await { second.state == SendState.Started }
    assertFalse(recording.exists())
    assertEquals(1, environment.commands.map { "$it" }.toSet().size)
    val message = environment.commands.first().getJSONObject("initialMessage")
    assertEquals("Fix the login page", message.getString("text"))
  }

  @Test fun aReplyThatOutlivesItsScreenReachesItsThreadOnce() {
    val recording = File(app.filesDir, "recordings/1766000000000.pcm")
    recording.parentFile!!.mkdirs()
    recording.writeBytes(ByteArray(32_000) { 1 })
    ReplyTo(ENVIRONMENT, THREAD, title = "Migrate", project = null).save(recording)
    environment.losesAnswers = true
    val first = ThreadModel(app, ENVIRONMENT, THREAD)
    first.send(FollowUp(THREAD, "Use the other table", recording))
    await { first.state is ThreadState.Unsure }

    environment.losesAnswers = false
    assertTrue(SendModel.of(app, recording).state is SendState.Reply)
    val second = ThreadModel(app, ENVIRONMENT, THREAD, recording)
    await { second.state == ThreadState.Sent }
    first.send(first.state as ThreadState.Unsure)
    await { first.state == ThreadState.Gone }
    assertFalse(recording.exists())
    assertEquals(1, environment.commands.map { "$it" }.toSet().size)
    assertEquals("message.dispatch", environment.commands.first().getString("type"))
    assertEquals("Use the other table", environment.commands.first().getString("text"))
  }

  @Test fun aSpokenAnswerThatOutlivesItsScreenArrivesOnce() {
    environment.question = """{"id": "name", "question": "Which name?", "options": []}"""
    val recording = File(app.filesDir, "recordings/1766000000000.pcm")
    recording.parentFile!!.mkdirs()
    recording.writeBytes(ByteArray(32_000) { 1 })
    val replyTo = ReplyTo(ENVIRONMENT, THREAD, title = "Migrate", project = null, "$REQUEST name")
    replyTo.save(recording)
    val first = AskModel(app, subject)
    await { first.state is AskState.Open }
    environment.losesAnswers = true
    val questions = (first.state as AskState.Open).ask as Questions
    first.send(Answer(questions, listOf(Given("Red", recording))))
    await { first.state is AskState.Unsure }

    environment.losesAnswers = false
    val intent = AskActivity.intent(app, replyTo, replyTo.asked!!, recording)
    val second = modelOf(screen(intent).setup())
    await { second.state is AskState.Answered }
    assertFalse(recording.exists())
    assertEquals(1, environment.commands.map { "$it" }.toSet().size)
    val answers = environment.commands.first().getJSONObject("answers")
    assertEquals("Red", answers.getString("name"))
  }

  private fun asking(tapped: Tapped? = null) =
    AskModel(app, subject, REQUEST, tapped)

  private fun opened() = asking().also { model -> await { model.state is AskState.Open } }

  private fun approving(): Intent {
    val request = JSONObject().put("id", REQUEST).put("kind", "command")
    val approval = Approval(THREAD, request, JSONObject().put("prompt", PROMPT))
    return AskActivity.intent(app, waiting(), approval, approves = true)
  }

  private fun screen(intent: Intent) = Robolectric.buildActivity(AskActivity::class.java, intent)

  private fun modelOf(screen: ActivityController<AskActivity>) =
    ViewModelProvider(screen.get())[AskModel::class.java]

  private fun AskModel.answer(text: String) =
    send(Answer((state as AskState.Open).ask as Questions, listOf(Given(text))))

  private fun AskModel.shown() = (state as AskState.Open).ask as Approval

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

  /** The models work on threads of their own and tell the main one, which is this. */
  private fun await(isDone: () -> Boolean) {
    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
    while (!isDone()) {
      check(System.nanoTime() < end) { "It took too long." }
      Thread.sleep(10)
      shadowOf(Looper.getMainLooper()).idle()
    }
  }
}
