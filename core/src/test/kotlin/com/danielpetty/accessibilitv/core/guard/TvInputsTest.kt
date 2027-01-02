package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TvInputsTest {
    private val hdmi = "com.example.tv/.ExternalInputService/HW2"
    private val apps = mapOf(10052 to "com.example.livetv", 10107 to "com.example.iptv")

    /** One session as Android writes it from version 11 on. In version 10, there are no sessionId and no callingPid, but there is a logUri. */
    private fun session(id: String, uid: Int, isOld: Boolean = false, session: String = "android.media.tv.ITvInputSession\$Stub\$Proxy@3f5dcb2", hardware: String = "null") = listOfNotNull(
        "    android.os.BinderProxy@e1b7a80: com.android.server.tv.TvInputManagerService\$SessionState@8f0a2b9",
        "      inputId: $id",
        "      sessionId: 6QkTWq0G7hEJXWtCh8Ps".takeUnless { isOld },
        "      client: android.media.tv.ITvInputClient\$Stub\$Proxy@5c6d7fe",
        "      seq: 0",
        "      callingUid: $uid",
        "      callingPid: 2342".takeUnless { isOld },
        "      userId: 0",
        "      sessionToken: android.os.BinderProxy@e1b7a80",
        "      session: $session",
        "      logUri: null".takeIf { isOld },
        "      hardwareSessionToken: $hardware",
    ).joinToString("") { "$it\n" }

    /** The whole report, with nothing but names made up. Most of it is about inputs that the TV has, and not about what it shows. */
    private fun report(vararg sessions: String, isOld: Boolean = false) = """
        |User Ids (Current user: 0):
        |  0
        |UserState (0):
        |  inputMap: inputId -> TvInputState
        |    $hdmi: TvInputState{info=TvInputInfo{id=$hdmi, pkg=com.example.tv, service=com.example.tv.ExternalInputService}, state=0}
        |    com.example.iptv/.ChannelService: TvInputState{info=TvInputInfo{id=com.example.iptv/.ChannelService, pkg=com.example.iptv, service=com.example.iptv.ChannelService}, state=0}
        |  packageSet:
        |    com.example.tv
        |    com.example.iptv
        |  clientStateMap: ITvInputClient -> ClientState
        |    android.os.BinderProxy@5c6d7fe: com.android.server.tv.TvInputManagerService${'$'}ClientState@1f0e2d3
        |      sessionTokens:
        |        android.os.BinderProxy@e1b7a80
        |      clientTokens: android.os.BinderProxy@5c6d7fe
        |      userId: 0
        |  serviceStateMap: ComponentName -> ServiceState
        |    ComponentInfo{com.example.tv/com.example.tv.ExternalInputService}: com.android.server.tv.TvInputManagerService${'$'}ServiceState@4a5b6c7
        |      sessionTokens:
        |        android.os.BinderProxy@e1b7a80
        |      service: android.media.tv.ITvInputService${'$'}Stub${'$'}Proxy@7c6b5a4
        |      callback: com.android.server.tv.TvInputManagerService${'$'}ServiceCallback@4d5e6f7
        |      bound: true
        |      reconnecting: false
        |  sessionStateMap: ITvInputSession -> SessionState
        |${sessions.joinToString("")}  ${if (isOld) "callbackSet" else "mCallbacks"}:
        |    android.media.tv.ITvInputManagerCallback${'$'}Stub${'$'}Proxy@9a8b7c6
        |  mainSessionToken: android.os.BinderProxy@e1b7a80
        |TvInputHardwareManager Info:
        |  mConnections: deviceId -> Connection
        |    2: Connection{ mHardwareInfo: TvInputHardwareInfo {id=2, type=9, audio_type=-2147483616, audio_addr=, hdmi_port=2, cable_connection_status=1}, mInfo: null }
        |  mHardwareInputIdMap: deviceId -> inputId
        |    2: $hdmi
        |  mInputMap: inputId -> inputInfo
        |    $hdmi: TvInputInfo{id=$hdmi, pkg=com.example.tv, service=com.example.tv.ExternalInputService}
        |
    """.trimMargin().trimEnd(' ')

    private fun read(report: String) = openInputs(report, apps::get)

    @Test
    fun `it finds what the TV shows, and which app does that`() {
        for (isOld in listOf(false, true)) {
            assertEquals(emptyList(), read(report(isOld = isOld)), "what the TV has is not what it shows")
            assertEquals(listOf(OpenInput(hdmi, "com.example.livetv")), read(report(session(hdmi, 10052, isOld), isOld = isOld)))
        }
        val two = report(session("com.example.iptv/.ChannelService", 10107), session(hdmi, 10052))
        assertEquals(listOf(OpenInput("com.example.iptv/.ChannelService", "com.example.iptv"), OpenInput(hdmi, "com.example.livetv")), read(two))
        // A box for cable TV that is connected with HDMI: its own app shows the input behind it.
        val box = report(session("com.example.iptv/.BoxService", 10052, hardware = "android.os.BinderProxy@77aa01c"), session(hdmi, 10107))
        assertEquals(listOf(OpenInput(hdmi, "com.example.iptv")), read(box).filter { it.isPartOfTv })
    }

    @Test
    fun `parts of the TV that share a number go by the app that the input comes from`() {
        assertEquals(listOf(OpenInput(hdmi, "com.example.tv")), read(report(session(hdmi, 1000))))
    }

    @Test
    fun `an input that is not there yet or not any more does not count`() {
        assertEquals(emptyList(), read(report(session(hdmi, 10052, session = "null"))))
        val changing = report(session("com.example.tv/.TunerService/HW0", 10052, session = "null"), session(hdmi, 10052))
        assertEquals(listOf(OpenInput(hdmi, "com.example.livetv")), read(changing))
    }

    @Test
    fun `whatever else Android may answer, there is no input`() {
        val whole = report(session(hdmi, 10052))
        for (part in listOf("", "Permission Denial: can't dump TvInputManagerService from pid=1234, uid=10123", whole.substringBefore("callingUid"), whole.substringBefore("session: "), whole.replace("callingUid: 10052", "callingUid: ?"))) {
            assertEquals(emptyList(), read(part).filter { it.app != "com.example.livetv" })
        }
        assertEquals(emptyList(), read(whole.substringBefore("callingUid")), "the report ends in the middle")
    }

    @Test
    fun `only hardware is a part of the TV`() {
        val ofTv = listOf(
            hdmi, "com.sony.dtv.tvinput.external/.ExternalTvInputService/HW2", "com.mediatek.tvinput/.tuner.TunerInputService/HW0",
            "com.mediatek.tvinput/.hdmi.HDMIInputService/HDMI100004", "com.tcl.tvinput/.TDTVInputService/HW1413742848",
        )
        for (id in ofTv) assertTrue(OpenInput(id, "app").isPartOfTv, id)
        for (id in listOf("com.example.iptv/.ChannelService", "com.example.iptv/.HW2", "com.example.iptv/.ChannelService/HDTV", "com.example.iptv/.ChannelService/HW2/3")) {
            assertEquals(false, OpenInput(id, "app").isPartOfTv, id)
        }
    }
}

class InputFinderTest {
    private val hdmi1 = OpenInput("com.example.tv/.HdmiService/HW5", "tv")
    private val hdmi2 = OpenInput("com.example.tv/.HdmiService/HW6", "tv")
    private val channel = OpenInput("com.example.iptv/.ChannelService", "iptv")

    /** Answers after [takesMs], as Android does, and not at all while it [hangs]. */
    private inner class Report : InputReport {
        var open: List<OpenInput>? = emptyList()
        var takesMs = 100L
        var hangs = false
        val askedMs = mutableListOf<Long>()
        private val answers = mutableListOf<Pair<Long, () -> Unit>>()

        override fun ask(answer: (List<OpenInput>?) -> Unit) {
            askedMs += nowMs
            val says = open
            if (!hangs) answers += nowMs + takesMs to { answer(says) }
        }

        fun deliver() {
            val due = answers.filter { it.first <= nowMs }
            answers -= due.toSet()
            due.forEach { it.second() }
        }
    }

    private val report = Report()
    private val finder = InputFinder(report)
    private var nowMs = 0L
    private var plays = false
    private var awake = true
    private var found: OpenInput? = null

    private fun run(seconds: Double, each: () -> Unit = {}) = repeat((seconds * 20).toInt()) {
        nowMs += 50
        report.deliver()
        found = finder.find(nowMs, plays, awake)
        each()
    }

    /** How long it takes until the answer is [what], in seconds. */
    private fun secondsUntil(what: OpenInput?): Double {
        val startMs = nowMs
        while (found != what && nowMs - startMs < 60_000) run(0.05)
        return (nowMs - startMs) / 1000.0
    }

    @Test
    fun `an input is found soon after its app has come to the front`() {
        for (openedS in listOf(0.0, 0.3, 0.9, 1.5, 3.0, 4.5)) {
            report.open = emptyList()
            finder.askAgain()
            run(60.0)
            assertNull(found)
            finder.askAgain()
            run(openedS)
            report.open = listOf(hdmi1)
            assertTrue(secondsUntil(hdmi1) < 3.3, "opened after $openedS s")
        }
    }

    @Test
    fun `after standby it is found at once, and as soon as ever when the TV takes a while until it shows anything`() {
        for (openedS in listOf(0.5, 0.9, 1.6, 4.0, 5.5, 8.0, 12.0, 25.0)) {
            report.open = emptyList()
            awake = false
            run(60.0)
            awake = true
            run(openedS)
            report.open = listOf(hdmi1)
            assertTrue(secondsUntil(hdmi1) < if (openedS < 2) 1.2 else 3.3, "opened after $openedS s")
        }
    }

    @Test
    fun `it is found a little later when nothing else has happened, and Android is left in peace`() {
        run(600.0)
        assertTrue(report.askedMs.size < 70, "asked ${report.askedMs.size} times in ten minutes")
        report.open = listOf(hdmi1)
        assertTrue(secondsUntil(hdmi1) in 0.0..10.2)
        val before = report.askedMs.size
        run(600.0) { assertEquals(hdmi1, found) }
        assertTrue(report.askedMs.size - before < 70)
    }

    @Test
    fun `however much happens, there are never more than two questions in a second`() {
        run(600.0) { finder.askAgain() }
        assertTrue(report.askedMs.zipWithNext().all { (a, b) -> b - a >= 500 })
    }

    @Test
    fun `an input that is closed is gone two seconds later`() {
        report.open = listOf(hdmi1)
        run(60.0)
        report.open = emptyList()
        finder.askAgain()
        assertTrue(secondsUntil(null) in 1.0..2.0)
    }

    @Test
    fun `the moment between two inputs is no end`() {
        report.open = listOf(hdmi1)
        run(60.0)
        report.open = emptyList()
        finder.askAgain()
        run(0.3) { assertEquals(hdmi1, found) }
        report.open = listOf(hdmi2)
        run(60.0) { assertEquals("tv", found?.app) }
        assertEquals(hdmi2, found)
        // And the next one gets as much time.
        report.open = emptyList()
        finder.askAgain()
        run(0.9) { assertEquals(hdmi2, found) }
    }

    @Test
    fun `channels from the internet are none, and of several inputs it stays the same one`() {
        report.open = listOf(channel)
        run(30.0) { assertNull(found) }
        val recorder = hdmi2.copy(app = "recorder")
        report.open = listOf(channel, hdmi1)
        run(30.0)
        report.open = listOf(recorder, hdmi1)
        run(30.0) { assertEquals(hdmi1, found) }
        report.open = listOf(recorder)
        run(30.0)
        assertEquals(recorder, found)
    }

    @Test
    fun `what an app plays counts more, and Android is not asked then`() {
        report.open = listOf(hdmi1)
        run(60.0)
        // The answer to the last question is still on its way.
        finder.askAgain()
        run(0.05)
        plays = true
        val before = report.askedMs.size
        run(600.0) { assertNull(found) }
        assertEquals(before, report.askedMs.size)
        plays = false
        run(0.1) { assertNull(found) }
        assertTrue(secondsUntil(hdmi1) < 0.2)
    }

    @Test
    fun `an input is also found soon when somebody opens it after an app has ended, or after standby`() {
        for (away in listOf({ plays = true }, { awake = false })) {
            report.open = emptyList()
            run(60.0)
            away()
            run(60.0)
            plays = false
            awake = true
            run(1.2)
            report.open = listOf(hdmi1)
            assertTrue(secondsUntil(hdmi1) < 3.3)
        }
    }

    @Test
    fun `an answer from before an app played does not count any more`() {
        run(60.0)
        report.takesMs = 2_000
        report.open = listOf(hdmi1)
        finder.askAgain()
        run(0.05)
        report.open = emptyList()
        plays = true
        run(1.0)
        plays = false
        run(30.0) { assertNull(found) }
    }

    @Test
    fun `in standby nobody is asked, and nothing changes`() {
        report.open = listOf(hdmi1)
        run(60.0)
        awake = false
        run(0.5)
        val before = report.askedMs.size
        report.open = emptyList()
        run(600.0) { assertEquals(hdmi1, found) }
        assertEquals(before, report.askedMs.size)
        awake = true
        assertTrue(secondsUntil(null) < 2.0)
    }

    @Test
    fun `no answer changes nothing`() {
        report.open = null
        run(30.0) { assertNull(found) }
        report.open = listOf(hdmi1)
        run(30.0)
        report.open = null
        run(60.0) { assertEquals(hdmi1, found) }
        report.hangs = true
        finder.askAgain()
        val before = report.askedMs.size
        run(60.0) { assertEquals(hdmi1, found) }
        assertTrue(report.askedMs.drop(before).zipWithNext().all { (a, b) -> b - a >= 3_000 }, "asks again although Android still writes")
        report.hangs = false
        report.open = emptyList()
        assertTrue(secondsUntil(null) < 15.0)
    }
}
