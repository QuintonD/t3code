package io.github.quintond.wristline

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.annotation.StringRes
import androidx.core.content.edit
import androidx.lifecycle.ViewModelProvider
import java.io.File
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import org.robolectric.annotation.GraphicsMode

private const val PROMPT = "pnpm db:migrate"
private const val NAME = """{"id": "name", "question": "Which name?", "options": []}"""

/** What may never go wrong: an approval that nobody gave, and words that are lost or sent twice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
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

  /** "Ask me later" is for questions. What a provider's own subagent asks is in its parent too. */
  @Test fun everyApprovalIsListedOnce() {
    fun thread(id: String, kind: String, more: String) = """{"id": "$id", "title": "$id",
      "status": "waiting", "activityRunStatus": "waiting", "pendingRuntimeRequest":
      {"id": "$id", "kind": "$kind", "createdAt": "2026-01-01T10:00:00.000Z"}, $more}"""
    val later = """"snoozedAt": "2026-01-01T11:00:00.000Z",
      "snoozedUntil": "9999-01-01T00:00:00.000Z""""
    val subagent = """"creationSource": "provider",
      "lineage": {"relationshipToParent": "subagent"}"""
    val threads = listOf(
      thread("approval put off", "command", later),
      thread("question put off", "user_input", later),
      thread("subagent", "command", subagent)
    )
    val shell = Shell(ENVIRONMENT, JSONObject("""{"threads": $threads}"""))

    assertEquals(listOf("approval put off"), shell.waiting().map { it.threadId })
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

  /** The next request must not take its place either, under a finger that is about to tap. */
  @Test fun anAnswerThatComesTooLateIsNotCalledDone() {
    val model = opened()
    environment.requestId = "next"
    model.send(Answer(model.shown(), approves = true))
    await { model.state != AskState.Sending }

    assertEquals(REQUEST, (model.state as AskState.Closed).refusedId)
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
    environment.question = NAME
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

  /** The user still thinks of the one they tapped, and could approve the next by mistake. */
  @Test fun tryingAgainStaysWithTheRequestThatWasTapped() {
    environment.hidesThreads = true
    val model = asking(Tapped(REQUEST, PROMPT, approves = true))
    await { model.state is AskState.Failed }
    environment.hidesThreads = false
    environment.requestId = "next"
    model.retry()
    await { model.state != AskState.Loading }

    assertEquals(REQUEST, (model.state as AskState.Closed).refusedId)
    // The second of two taps can come only now.
    model.retry()
    assertTrue(model.state is AskState.Closed)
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

  /** Nor does the next request take its place, which the user has not been told of. */
  @Test fun aTapThatDoesNotCountStaysWithItsRequest() {
    shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(true)
    environment.requestId = "next"
    val model = modelOf(screen(approving()).setup())
    await { model.state != AskState.Loading }

    assertEquals(R.string.approval_closed, (model.state as AskState.Closed).text)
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
    for (requestId in listOf(REQUEST, "next")) {
      val screen = screen(approving(requestId)).setup()
      val model = modelOf(screen)
      await { model.state is AskState.Closed }
      screen.pause().stop().destroy()
    }

    val notices = app.getSystemService(NotificationManager::class.java).activeNotifications
    assertEquals(2, notices.size)
    val extras = notices.first().notification.extras
    assertEquals("Migrate", extras.getString(Notification.EXTRA_TITLE))
    assertEquals(app.getString(R.string.approval_closed), extras.getString(Notification.EXTRA_TEXT))
  }

  @Test fun aRecordingStaysUntilItsThreadIsConfirmed() {
    val recording = recorded()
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
    val recording = recorded(replyTo())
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

  /** What the agent waits for can change below it, and the computer can be out of reach meanwhile. */
  @Test fun aRefusalStaysWhenItsScreenIsReadAgain() {
    environment.refuses = true
    val request = opened()
    val thread = ThreadModel(app, ENVIRONMENT, THREAD)
    environment.hidesThreads = true
    request.send(Answer(request.shown(), approves = true))
    thread.send(FollowUp(THREAD, "Use the other table", recorded(replyTo())))
    await { request.state is AskState.Failed && thread.state is ThreadState.Failed }

    environment.hidesThreads = false
    request.retry()
    thread.load()
    await { request.state is AskState.Open && thread.state is ThreadState.Open }
    val refusal = (request.state as AskState.Open).refusal!!
    val before = thread.state as ThreadState.Open
    assertEquals(refusal, before.refusal)
    assertEquals(REQUEST, before.glance.ask!!.requestId)

    environment.isPending = false
    thread.load()
    await { thread.state !== before }
    val after = thread.state as ThreadState.Open
    assertEquals(refusal, after.refusal)
    assertNull(after.glance.ask)
  }

  @Test fun aSpokenAnswerThatOutlivesItsScreenArrivesOnce() {
    environment.question = NAME
    val replyTo = replyTo("$REQUEST name")
    val recording = recorded(replyTo)
    val first = AskModel(app, subject)
    await { first.state is AskState.Open }
    environment.losesAnswers = true
    first.answer("Red", recording)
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

  /** The words counted, so offering them again would tell the agent twice. */
  @Test fun anOlderScreenDoesNotForgetWhatMayHaveArrived() {
    environment.question = NAME
    val recording = recorded(replyTo("$REQUEST name"))
    val (first, older) = List(2) { AskModel(app, subject) }
    await { first.state is AskState.Open && older.state is AskState.Open }
    environment.losesAnswers = true
    first.answer("Red", recording)
    await { first.state is AskState.Unsure }

    environment.losesAnswers = false
    older.answer("Blue", recording)
    await { older.state is AskState.Closed }
    assertEquals(R.string.answered_before, (older.state as AskState.Closed).text)
    assertFalse(recording.exists())
    val answers = environment.commands.map { it.getJSONObject("answers").getString("name") }
    assertEquals(setOf("Red"), answers.toSet())
  }

  /** Home would offer them again otherwise. The agent has them from another screen. */
  @Test fun wordsThatCountedAreForgottenWhenThatIsFoundOutLater() {
    environment.question = NAME
    val recording = recorded(replyTo("$REQUEST name"))
    val (first, same) = List(2) { AskModel(app, subject) }
    await { first.state is AskState.Open && same.state is AskState.Open }
    first.answer("Red")
    await { first.state is AskState.Answered }
    environment.hidesThreads = true
    same.answer("Red", recording)
    await { same.state is AskState.Failed }
    assertTrue(recording.exists())

    environment.hidesThreads = false
    same.retry()
    await { same.state is AskState.Answered }
    assertFalse(recording.exists())
    assertNull(ReplyTo.of(recording))
  }

  /** They did not count, so only the user may delete them. */
  @Test fun wordsThatDidNotCountStayWhenThatIsFoundOutLater() {
    environment.question = NAME
    val recording = recorded(replyTo("$REQUEST name"))
    val (first, other) = List(2) { AskModel(app, subject) }
    await { first.state is AskState.Open && other.state is AskState.Open }
    first.answer("Blue")
    await { first.state is AskState.Answered }
    environment.hidesThreads = true
    other.answer("Red", recording)
    await { other.state is AskState.Failed }

    environment.hidesThreads = false
    other.retry()
    await { other.state is AskState.Closed }
    assertTrue(recording.exists())
  }

  /** The next request must not take the place of the one that the user spoke to. */
  @Test fun tryingAgainAfterALostRecordingStaysWithItsRequest() {
    environment.question = NAME
    val model = AskModel(app, subject)
    await { model.state is AskState.Open }
    model.answer("Red", recorded().also { it.delete() })
    await { model.state is AskState.Failed }
    environment.requestId = "next"
    model.retry()
    await { model.state != AskState.Loading }

    assertEquals(REQUEST, (model.state as AskState.Closed).refusedId)
  }

  /** The first never arrived, so the last word of the user counts. */
  @Test fun anAnswerThatWasReplacedIsNotApplied() {
    environment.question = NAME
    val answer = replyTo("$REQUEST name")
    val recording = recorded(answer)
    val model = AskModel(app, subject)
    await { model.state is AskState.Open }
    val asked = (model.state as AskState.Open).ask as Questions
    Answer(asked, listOf(Given("Red", recording))).mark(isSent = true)

    model.answer("Blue", recording)
    await { model.state is AskState.Answered }
    val command = environment.commands.single()
    assertEquals("Blue", command.getJSONObject("answers").getString("name"))
    assertFalse(recording.exists())
  }

  @Test fun whatWasSaidIsOfferedOnlyToItsOwnQuestion() {
    environment.question = NAME
    val other = keptFor("$REQUEST colour")
    await { other.state is AskState.Open }
    assertNull(other.hearing.spoken)

    val earlier = keptFor("earlier name")
    await { earlier.state !is AskState.Loading }
    assertTrue(earlier.state is AskState.Closed)
    assertNull(earlier.hearing.spoken)

    val own = keptFor("$REQUEST name")
    await { own.hearing.spoken?.words != null }
    assertEquals("$REQUEST name", own.hearing.spoken!!.asked)
    assertTrue(environment.commands.isEmpty())
  }

  /** Android can do so hours later, when the words may no longer be wanted. */
  @Test fun aRebuiltScreenDoesNotSendByItself() {
    environment.question = NAME
    val answer = replyTo("$REQUEST name").with(
      JSONObject()
        .put("type", "runtime-request.respond")
        .put("requestId", REQUEST)
        .put("answers", JSONObject().put("name", "Red"))
    )
    val asking = AskActivity.intent(app, answer, answer.asked!!, recorded(answer))
    assertTrue(modelOf(screen(asking).setup(Bundle())).state is AskState.Unsure)

    val file = recorded()
    val reply = replyTo().with(FollowUp(THREAD, "Use the other table", file).command)
    reply.save(file)
    val replying = Robolectric.buildActivity(
      ThreadActivity::class.java,
      ThreadActivity.intent(app, reply, file)
    ).setup(Bundle())
    val model = ViewModelProvider(replying.get())[ThreadModel::class.java]
    assertTrue(model.state is ThreadState.Unsure)
  }

  /** One can lie below home while the user opens the recording from there. */
  @Test fun onlyOneScreenAtATimeSendsARecording() {
    environment.question = NAME
    val recording = recorded(replyTo("$REQUEST name"))
    val (first, second) = List(2) { AskModel(app, subject) }
    await { first.state is AskState.Open && second.state is AskState.Open }
    val reply = ThreadModel(app, ENVIRONMENT, THREAD)
    val start = SendModel.of(app, recording)

    first.answer("Red", recording)
    second.answer("Blue", recording)
    reply.send(FollowUp(THREAD, "Blue", recording))
    start.useForThread()
    assertEquals(AskState.Sending, first.state)
    assertEquals(R.string.send_elsewhere, (second.state as AskState.Unsure).problem)
    assertEquals(R.string.send_elsewhere, (reply.state as ThreadState.Unsure).problem)
    assertEquals(SendState.Elsewhere, start.state)

    await { first.state is AskState.Answered }
    assertEquals("Red", environment.commands.single().getJSONObject("answers").getString("name"))
  }

  /** The words become a reply when their question is closed, and an older screen still has them. */
  @Test fun aReplyThatMayHaveArrivedIsNotForgotten() {
    environment.question = NAME
    val answer = replyTo("$REQUEST name")
    val recording = recorded(answer)
    val unsure = recorded(answer.with(JSONObject().put("requestId", REQUEST)), at = 1766000000001)
    val screens = List(3) { AskModel(app, subject) }
    await { screens.all { it.state is AskState.Open } }
    val (old, same, other) = screens
    other.answer("Red")
    await { other.state is AskState.Answered }
    // It would be a second message if the answer had arrived.
    assertEquals(answer.asked, ReplyTo.of(unsure)!!.asked)

    val reply = ReplyTo.of(recording)!!
    assertNull(reply.asked)
    val sent = FollowUp(THREAD, "Blue", recording).command
    reply.with(sent).save(recording)
    old.answer("Blue", recording)
    val rebuilt = keptBy(answer, recording)
    await { old.state is AskState.Closed && rebuilt.state is AskState.Closed }
    same.answer("Red", recording)
    await { same.state is AskState.Answered }
    assertEquals("$sent", "${ReplyTo.of(recording)!!.sent}")
  }

  /** Whoever leaves while something is sent takes it for done. */
  @Test fun aFailureThatNobodySawIsToldOnce() {
    for (sending in everySending()) {
      environment.losesAnswers = true
      sending.begin()
      sending.onScreen(false)
      await { sending.hasFailed() }
      assertTold(sending)

      sending.onScreen(true)
      assertTrue(told().isEmpty())
      sending.onScreen(false)
      assertTrue(told().isEmpty())
    }
  }

  /** The first screen can still wait for its own answer, or is left only after the second. */
  @Test fun aFailureIsForgottenOnceTheRequestIsAnswered() {
    for (isLeftFirst in listOf(true, false)) {
      environment.reopen()
      environment.losesAnswers = true
      val first = asking(Tapped(REQUEST, PROMPT, approves = true))
      first.onScreen(true)
      await { first.state is AskState.Unsure }
      if (isLeftFirst) first.onScreen(false)
      assertEquals(isLeftFirst, told().isNotEmpty())

      environment.losesAnswers = false
      val second = asking(Tapped(REQUEST, PROMPT, approves = true))
      await { second.state is AskState.Answered }
      first.onScreen(false)
      assertTrue(told().isEmpty())
    }
  }

  /** Android can end the app at any time, and then brings back only its service. */
  @Test fun whatAndroidCutOffIsTold() {
    val disk = app.getSharedPreferences("under_way", Context.MODE_PRIVATE)
    var left = emptyMap<String, Any?>()
    for (sending in everySending()) {
      environment.losesAnswers = true
      sending.begin()
      left = disk.all
      // It only holds the app for this, which is not to be taken for alerts.
      val holds = Robolectric.buildService(FollowService::class.java).create()
      holds.get().onStartCommand(shadowOf(app).nextStartedService, 0, 1)
      await { sending.hasFailed() }
      assertTrue(disk.all.isEmpty())
      app.getSystemService(NotificationManager::class.java).cancelAll()

      disk.edit { for ((id, saved) in left) putString(id, saved as String) }
      val service = Robolectric.buildService(FollowService::class.java).create()
      service.get().onStartCommand(null, 0, 1)
      assertTold(sending)
      assertTrue(disk.all.isEmpty())
      // The alerts were not on.
      assertFalse(FollowService.isRunning)
      assertTrue(shadowOf(service.get()).isStoppedBySelf)
      service.destroy()
      app.getSystemService(NotificationManager::class.java).cancelAll()
    }

    // Or the user opens the app before Android brings the service back.
    disk.edit { for ((id, saved) in left) putString(id, saved as String) }
    val home = Robolectric.buildActivity(MainActivity::class.java).create()
    assertEquals(1, told().size)
    home.destroy()

    // They were, and nobody destroys a service whose app is ended.
    Robolectric.buildService(FollowService::class.java).create().startCommand(0, 1)
    val service = Robolectric.buildService(FollowService::class.java).create()
    service.get().onStartCommand(null, 0, 1)
    assertNotNull(shadowOf(service.get()).lastForegroundNotification)
    service.destroy()
  }

  @Test fun aTapThatCouldNotBeSentIsTold() {
    environment.hidesThreads = true
    val model = asking(Tapped(REQUEST, PROMPT, approves = true))
    await { model.state is AskState.Failed }
    assertEquals(1, told().size)

    // This only reads, but whoever leaves takes it for the approval.
    model.onScreen(true)
    environment.hidesThreads = false
    model.retry()
    model.onScreen(false)
    await { model.state is AskState.Open }
    val text = told().single().extras.getString(Notification.EXTRA_TEXT)
    assertEquals(app.getString(R.string.needs_approval), text)
    assertTrue(environment.commands.isEmpty())
  }

  /** Android soon freezes an app that the user has left, unless a service holds it. */
  @Test fun aServiceHoldsTheAppForAsLongAsItSends() {
    for (sending in everySending()) {
      environment.losesAnswers = true
      sending.begin()
      val start = shadowOf(app).nextStartedService
      val service = Robolectric.buildService(FollowService::class.java, start).create()
      // Or Android would not bring it back to tell what it cut off.
      assertEquals(Service.START_STICKY, service.get().onStartCommand(start, 0, 1))
      val shadow = shadowOf(service.get())
      assertNotNull(shadow.lastForegroundNotification)
      assertFalse(shadow.isStoppedBySelf)

      await { sending.hasFailed() }
      service.withIntent(shadowOf(app).nextStartedService).startCommand(0, 2)
      assertTrue(shadow.isStoppedBySelf)
      service.destroy()
    }
  }

  /** Something under way, on a screen that the user can leave. */
  private class Sending(
    val begin: () -> Unit,
    val onScreen: (Boolean) -> Unit,
    val hasFailed: () -> Boolean,
    @StringRes val problem: Int,
    val opens: Intent
  )

  /** All that the watch sends for the user, each made ready only when it is its turn. */
  private fun everySending() = sequence {
    val unconfirmed = R.string.approval_unconfirmed
    val approval = opened()
    yield(
      Sending(
        { approval.send(Answer(approval.shown(), approves = true)) },
        approval::onScreen,
        { approval.state is AskState.Unsure },
        unconfirmed,
        AskActivity.intent(app, subject, REQUEST)
      )
    )

    environment.reopen()
    lateinit var tapped: AskModel
    yield(
      Sending(
        { tapped = asking(Tapped(REQUEST, PROMPT, approves = true)) },
        { tapped.onScreen(it) },
        { tapped.state is AskState.Unsure },
        unconfirmed,
        AskActivity.intent(app, subject, REQUEST)
      )
    )

    environment.reopen()
    environment.question = NAME
    val answer = opened()
    val spoken = recorded(replyTo("$REQUEST name"))
    yield(
      Sending(
        { answer.answer("Red", spoken) },
        answer::onScreen,
        { answer.state is AskState.Unsure },
        unconfirmed,
        SendActivity.intent(app, spoken)
      )
    )

    val reply = ThreadModel(app, ENVIRONMENT, THREAD)
    val message = FollowUp(THREAD, "Use the other table", recorded(replyTo(), at = 1766000000001))
    yield(
      Sending(
        { reply.send(message) },
        reply::onScreen,
        { reply.state is ThreadState.Unsure },
        unconfirmed,
        SendActivity.intent(app, message.recording)
      )
    )

    // It asks for the projects first.
    environment.losesAnswers = false
    val start = SendModel.of(app, recorded(at = 1766000000002))
    await { start.project != null }
    yield(
      Sending(
        start::start,
        start::onScreen,
        { start.state is SendState.Unsure },
        R.string.send_unconfirmed,
        SendActivity.intent(app, start.recording)
      )
    )
  }

  /** Once, with the reason and the way back, on the channel that alerts. */
  private fun assertTold(sending: Sending) {
    val notice = told().single()
    val text = notice.extras.getString(Notification.EXTRA_TEXT)
    assertEquals(app.getString(sending.problem), text)
    assertTrue(sending.opens.filterEquals(shadowOf(notice.contentIntent).savedIntent))
    assertEquals("WAITING", notice.channelId)
  }

  private fun told() = app.getSystemService(NotificationManager::class.java).activeNotifications
    .map { it.notification }

  private fun recorded(replyTo: ReplyTo? = null, at: Long = 1766000000000): File {
    val recording = File(app.filesDir, "recordings/$at.pcm")
    recording.parentFile!!.mkdirs()
    recording.writeBytes(ByteArray(32_000) { 1 })
    replyTo?.save(recording)
    return recording
  }

  private fun replyTo(asked: String? = null) =
    ReplyTo(ENVIRONMENT, THREAD, title = "Migrate", project = null, asked)

  /** Opened from home with a recording that answers the question [asked]. */
  private fun keptFor(asked: String) = replyTo(asked).let { keptBy(it, recorded(it)) }

  private fun keptBy(replyTo: ReplyTo, recording: File): AskModel {
    val asked = replyTo.asked!!
    val unsent = Unsent(asked, recording, asksToSend = true)
    return AskModel(app, subject, Questions.requestOf(asked), unsent = unsent)
  }

  private fun asking(tapped: Tapped? = null) =
    AskModel(app, subject, REQUEST, tapped)

  private fun opened() = asking().also { model -> await { model.state is AskState.Open } }

  private fun approving(requestId: String = REQUEST): Intent {
    val request = JSONObject().put("id", requestId).put("kind", "command")
    val approval = Approval(THREAD, request, JSONObject().put("prompt", PROMPT))
    return AskActivity.intent(app, waiting(), approval, approves = true)
  }

  private fun screen(intent: Intent) = Robolectric.buildActivity(AskActivity::class.java, intent)

  private fun modelOf(screen: ActivityController<AskActivity>) =
    ViewModelProvider(screen.get())[AskModel::class.java]

  private fun AskModel.answer(text: String, recording: File? = null) =
    send(Answer((state as AskState.Open).ask as Questions, listOf(Given(text, recording))))

  private fun AskModel.shown() = (state as AskState.Open).ask as Approval

  private fun waiting() =
    Waiting(ENVIRONMENT, THREAD, REQUEST, "Migrate", null, isQuestion = false, false, null)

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
