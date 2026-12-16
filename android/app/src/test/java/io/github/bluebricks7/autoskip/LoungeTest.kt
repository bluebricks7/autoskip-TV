package io.github.bluebricks7.autoskip

import io.github.bluebricks7.autoskip.lounge.AdListener
import io.github.bluebricks7.autoskip.lounge.AdSkipDecider
import io.github.bluebricks7.autoskip.lounge.EventChunkParser
import io.github.bluebricks7.autoskip.lounge.LoungeAuth
import io.github.bluebricks7.autoskip.lounge.LoungeClient
import io.github.bluebricks7.autoskip.lounge.PairingRefused
import io.github.bluebricks7.autoskip.lounge.RunnerEvents
import io.github.bluebricks7.autoskip.lounge.SkipRunner
import io.github.bluebricks7.autoskip.lounge.TvForgotten
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private fun chunk(json: String) = "${json.length}\n$json\n"

private val SESSION = chunk("""[[0,["c","SID1","",8]],[1,["S","GS1"]]]""")

private fun adPlaying(id: Int, key: String, enabled: Boolean) =
    chunk(
        """[[$id,["adPlaying",{"adVideoId":"$key","adTitle":"Ad 🎬 [x]","isSkippable":"true","isSkipEnabled":"$enabled"}]]]""")

private fun adState(id: Int, state: Int, enabled: Boolean) =
    chunk("""[[$id,["onAdStateChange",{"adState":"$state","currentTime":"5","isSkipEnabled":"$enabled"}]]]""")

class AdSkipDeciderTest {
  private var now = 1_000L
  private val decider = AdSkipDecider(clock = { now })

  @Test
  fun waitsForSkipThenRetriesThreeTimesAtMost() {
    decider.adStarted("a")
    assertFalse(decider.shouldSkip(false))
    assertTrue(decider.shouldSkip(true))
    now += 1_000
    assertFalse(decider.shouldSkip(true)) // too soon
    now += 1_000
    assertTrue(decider.shouldSkip(true))
    now += 2_000
    assertTrue(decider.shouldSkip(true))
    now += 2_000
    assertFalse(decider.shouldSkip(true)) // used up
    decider.adStarted("a") // the TV repeats this event, which must not reset the count
    assertFalse(decider.shouldSkip(true))
    decider.adStarted("b")
    assertTrue(decider.shouldSkip(true))
  }
}

class EventChunkParserTest {
  @Test
  fun joinsLinesAndIgnoresBracketsInText() {
    val parser = EventChunkParser()
    assertNull(parser.feed("99"))
    assertNull(parser.feed("""[[7,["adPlaying",{"adTitle":"a \"]] 🎬"}]]"""))
    val events = parser.feed("]")
    assertEquals(7, events!!.getJSONArray(0).getInt(0))
    assertNull(parser.feed("12"))
    assertNotNull(parser.feed("""[[8,["noop"]]]"""))
  }
}

class LoungeClientTest {
  private val server = MockWebServer()
  private lateinit var client: LoungeClient
  private val commands = CopyOnWriteArrayList<String>()
  private val streams = ConcurrentLinkedQueue<MockResponse>()
  @Volatile private var bindStatus = 200
  @Volatile private var refreshBody = """{"screens":[{"screenId":"S","loungeToken":"T2"}]}"""
  @Volatile private var pairResponse = MockResponse().setResponseCode(404).setBody("<html>")

  private val nothing =
      object : AdListener {
        override fun adPlaying(adKey: String?, skippable: Boolean, skipEnabled: Boolean) {}

        override fun adState(skipped: Boolean, skipEnabled: Boolean) {}

        override fun contentPlaying() {}
      }

  @Before
  fun start() {
    server.dispatcher =
        object : Dispatcher() {
          override fun dispatch(request: RecordedRequest): MockResponse {
            val url = request.requestUrl!!
            return when {
              url.encodedPath.endsWith("get_screen") -> pairResponse
              url.encodedPath.endsWith("get_lounge_token_batch") -> {
                bindStatus = 200
                MockResponse().setBody(refreshBody)
              }
              request.method == "GET" ->
                  streams.poll() ?: MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
              url.queryParameter("SID") != null -> {
                commands += "${url.queryParameter("SID")} ${request.body.readUtf8()}"
                MockResponse().setBody("ok")
              }
              bindStatus != 200 -> MockResponse().setResponseCode(bindStatus)
              else -> MockResponse().setBody(SESSION)
            }
          }
        }
    server.start()
    client = LoungeClient("test", server.url("/api/lounge"))
  }

  @After fun stop() = server.shutdown()

  @Test
  fun pairsWithSpacesInTheCode() {
    pairResponse = MockResponse().setBody("""{"screen":{"screenId":"S","loungeToken":"T","name":"Den"}}""")
    val auth = client.pair("123 456")
    assertEquals("S", auth.screenId)
    assertEquals("Den", auth.screenName)
    assertEquals("pairing_code=123456", server.takeRequest().body.readUtf8())
  }

  @Test
  fun refusedCodeIsReportedAsSuch() {
    assertThrows(PairingRefused::class.java) { client.pair("000") }
  }

  @Test
  fun forgottenTvIsReportedAsSuch() {
    client.auth = LoungeAuth("S", null)
    refreshBody = """{"screens":[]}"""
    assertThrows(TvForgotten::class.java) { client.refresh() }
  }

  @Test
  fun expiredTokenMakesConnectFail() {
    client.auth = LoungeAuth("S", "T")
    bindStatus = 401
    assertFalse(client.connect(nothing))
    assertNull(client.auth!!.loungeToken)
  }

  private class Recorder(skips: Int = 2) : RunnerEvents {
    val log = CopyOnWriteArrayList<String>()
    val skipped = CountDownLatch(skips)

    override fun linked(tvName: String?) {
      log += "linked"
    }

    override fun waiting(reason: String) {
      log += "waiting"
    }

    override fun adStarted(skippable: Boolean) {
      log += "ad"
    }

    override fun skipSent(accepted: Boolean, firstForThisAd: Boolean) {
      log += "skip $accepted $firstForThisAd"
      skipped.countDown()
    }

    override fun authChanged(auth: LoungeAuth) {
      log += "auth ${auth.loungeToken}"
    }

    override fun unlinked() {
      log += "unlinked"
    }
  }

  @Test
  fun refreshesTokenSkipsAndReconnectsAfterTheSessionEnds() {
    bindStatus = 401 // the saved token has expired
    streams +=
        MockResponse()
            .setBody(
                adPlaying(2, "a", false) + adPlaying(3, "a", false) + adState(4, 1081, true) + adState(5, 1082, false))
    streams += MockResponse().setBody(adPlaying(2, "b", true)).setSocketPolicy(SocketPolicy.KEEP_OPEN)
    client.auth = LoungeAuth("S", "T")
    val recorder = Recorder()
    var now = 0L
    val decider = AdSkipDecider(clock = { now += 5_000; now })
    val runner = SkipRunner(client, recorder, decider, maxBackoffMillis = 50)
    val worker = thread { runner.run() }
    assertTrue(recorder.skipped.await(15, TimeUnit.SECONDS))
    runner.stop()
    worker.join(5_000)
    assertFalse("the runner must stop promptly", worker.isAlive)
    // The first session is short, so the runner waits a moment before linking again.
    assertEquals(
        listOf("auth T2", "linked", "ad", "skip true true", "waiting", "linked", "ad", "skip true true"),
        recorder.log.take(8))
    assertEquals("SID1 count=1&ofs=1&req0__sc=skipAd", commands[0])
  }

  @Test
  fun stopEndsASilentSession() {
    client.auth = LoungeAuth("S", "T")
    val recorder = Recorder()
    val runner = SkipRunner(client, recorder)
    val worker = thread { runner.run() }
    val deadline = System.currentTimeMillis() + 5_000
    while ("linked" !in recorder.log && System.currentTimeMillis() < deadline) Thread.sleep(10)
    Thread.sleep(200)
    runner.stop()
    worker.join(5_000)
    assertFalse(worker.isAlive)
  }

  @Test
  fun runnerStopsWhenTheTvWasUnlinked() {
    client.auth = LoungeAuth("S", null)
    refreshBody = """{"screens":[]}"""
    val recorder = Recorder()
    SkipRunner(client, recorder).run()
    assertEquals(listOf("unlinked"), recorder.log)
  }
}

class ButtonSkipperTest {
  private var now = 0L
  private val skipper = io.github.bluebricks7.autoskip.lounge.ButtonSkipper(clock = { now })

  @Test
  fun recognisesOnlyTheSkipButton() {
    val isSkip = io.github.bluebricks7.autoskip.lounge.ButtonSkipper::isSkipButton
    assertTrue(isSkip("com.google.android.youtube:id/skip_ad_button", null, null))
    assertTrue(isSkip(null, " Skip ", null))
    assertTrue(isSkip(null, null, "Skip ad"))
    assertTrue(isSkip(null, "Skip ads", null))
    assertFalse(isSkip(null, "Skip this video in 5", null))
    assertFalse(isSkip("com.google.android.youtube:id/next_button", "Next", null))
    assertFalse(isSkip("com.example:id/skip_intro", "Skip intro", null))
  }

  @Test
  fun pressesThreeTimesPerAdAndStartsAgainForTheNextAd() {
    assertTrue(skipper.skipShown())
    now += 500
    assertFalse(skipper.skipShown()) // too soon
    now += 1_500
    assertTrue(skipper.skipShown())
    now += 2_000
    assertTrue(skipper.skipShown())
    now += 2_000
    assertFalse(skipper.skipShown()) // used up
    now += 10_000 // the button was gone for a while: the next ad
    assertTrue(skipper.skipShown())
  }
}

class TvListTest {
  private val tvList = io.github.bluebricks7.autoskip.lounge.TvList
  private val den = LoungeAuth("A", "t1", "d1", "Den")
  private val bedroom = LoungeAuth("B", null, "d2", "Bedroom")

  @Test
  fun savesAndReadsBack() {
    assertEquals(listOf(den, bedroom), tvList.decode(tvList.encode(listOf(den, bedroom))))
    assertEquals(emptyList<LoungeAuth>(), tvList.decode(null))
    assertEquals(emptyList<LoungeAuth>(), tvList.decode("{not json"))
  }

  @Test
  fun linkingAgainReplacesInPlace() {
    val again = LoungeAuth("A", "t9", "d9", "Den")
    assertEquals(listOf(again, bedroom), tvList.upsert(listOf(den, bedroom), again))
    assertEquals(listOf(den, bedroom), tvList.upsert(listOf(den), bedroom))
  }

  @Test
  fun newTokensKeepTheChosenNameAndNeverBringBackAnUnlinkedTv() {
    val fresh = LoungeAuth("A", "t2", "d1", "YouTube on TV")
    assertEquals(listOf(den.copy(loungeToken = "t2"), bedroom), tvList.withNewTokens(listOf(den, bedroom), fresh))
    assertNull(tvList.withNewTokens(listOf(bedroom), fresh))
  }

  @Test
  fun suggestsNamesThatArentTaken() {
    assertEquals("TV", tvList.suggestName(emptyList()))
    assertEquals("TV", tvList.suggestName(listOf(den)))
    assertEquals("TV 2", tvList.suggestName(listOf(den.copy(screenName = "TV"))))
    assertEquals("TV 3", tvList.suggestName(listOf(den.copy(screenName = "TV"), bedroom.copy(screenName = "tv 2"))))
  }
}
