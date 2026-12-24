package com.danielpetty.accessibilitv.core.assistant

import com.danielpetty.accessibilitv.core.settings.AdAction
import com.danielpetty.accessibilitv.core.settings.AdHandling
import com.danielpetty.accessibilitv.core.settings.AppRule
import com.danielpetty.accessibilitv.core.settings.CaptionPace
import com.danielpetty.accessibilitv.core.settings.QuietHours
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.Strength
import com.danielpetty.accessibilitv.core.settings.isWeakenedBy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SettingsToolsTest {
    private val youtube = KnownApp("YouTube", "com.google.android.youtube.tv")
    private val prime = KnownApp("Prime Video", "com.amazon.amazonvideo.livingroom")
    private val tools = SettingsTools(listOf(youtube, prime, KnownApp("YouTube TV", "com.google.android.youtube.tvunplugged")))

    private fun call(name: String, input: String) = ToolCall("1", name, Json.parseToJsonElement(input).jsonObject)
    private fun applied(name: String, input: String, from: Settings = Settings()): Settings =
        assertIs<ToolOutcome.Apply>(tools.decide(call(name, input), from)).change.applyTo(from)

    @Test
    fun `louder adverts in one app can be turned down further at once`() {
        val after = applied("set_ad_handling", """{"app":"youtube","action":"soften","soften_db":14}""")
        assertEquals(AppRule(adAction = AdAction.SOFTEN, adSoftenDb = 14.0), after.apps[youtube.packageName])
        assertEquals(Settings().ads, after.ads, "other apps keep the general setting")
    }

    @Test
    fun `letting more sound through needs agreement`() {
        val louder = listOf(
            call("set_ad_handling", """{"app":null,"action":"leave","soften_db":null}"""),
            call("set_ad_handling", """{"app":"Prime Video","action":null,"soften_db":2}"""),
            call("set_protection", """{"strength":"gentle","extra_care_db":null,"lift_quiet_speech_db":null}"""),
            call("set_protection", """{"strength":null,"extra_care_db":null,"lift_quiet_speech_db":8}"""),
            call("set_app_care", """{"app":"YouTube","strength":"gentle","soften_db":null}"""),
        )
        for (call in louder) assertIs<ToolOutcome.AskFirst>(tools.decide(call, Settings()), call.toString())
    }

    @Test
    fun `a change is described by what it does`() {
        val outcome = tools.decide(call("set_quiet_hours", """{"enabled":true,"start":"21:30","end":"7:00","soften_db":6}"""), Settings())
        val change = assertIs<ToolOutcome.Apply>(outcome).change
        assertEquals("Quiet hours: 21:30 to 07:00, everything turned down by 6 dB", change.summary)
        assertEquals(QuietHours(true, 21 * 60 + 30, 7 * 60, 6.0), change.applyTo(Settings()).quietHours)
    }

    @Test
    fun `subtitle wishes never need agreement`() {
        val after = applied(
            "set_subtitles",
            """{"enabled":true,"size_percent":150,"position":"top","pace":"calm","translate_to":"es","describe_sounds":false,"fix_mistakes":null}""",
        ).subtitles
        assertTrue(after.enabled && after.atTop && !after.describeSounds && after.polish)
        assertEquals(1.5, after.textScale)
        assertEquals(CaptionPace.CALM, after.pace)
        assertEquals("es", after.translateTo)
        val back = applied("set_subtitles", """{"translate_to":"off"}""", from = Settings(subtitles = after))
        assertEquals(null, back.subtitles.translateTo)
    }

    @Test
    fun `an exact app name wins over a longer one that contains it, and unknown names are refused`() {
        assertEquals(setOf(youtube.packageName), applied("set_app_care", """{"app":"You Tube","strength":"strong","soften_db":3}""").apps.keys)
        val unknown = assertIs<ToolOutcome.Reject>(tools.decide(call("set_app_care", """{"app":"Netflix","strength":"strong","soften_db":3}"""), Settings()))
        assertTrue("Prime Video" in unknown.reason)
    }

    @Test
    fun `values out of range, of the wrong type or missing are refused and not clamped`() {
        val bad = listOf(
            "set_ad_handling" to """{"app":null,"action":"soften","soften_db":99}""",
            "set_ad_handling" to """{"app":null,"action":"soften","soften_db":-3}""",
            "set_ad_handling" to """{"app":null,"action":"soften","soften_db":"12"}""",
            "set_ad_handling" to """{"app":null,"action":"explode","soften_db":3}""",
            "set_ad_handling" to """{}""",
            "set_quiet_hours" to """{"enabled":"yes","start":null,"end":null,"soften_db":3}""",
            "set_quiet_hours" to """{"enabled":true,"start":"25:00","end":null,"soften_db":3}""",
            "set_protection" to """{"strength":["strong"],"extra_care_db":3,"lift_quiet_speech_db":null}""",
            "set_subtitles" to """{"translate_to":"es; rm -rf"}""",
            "delete_everything" to """{}""",
        )
        for ((name, input) in bad) assertIs<ToolOutcome.Reject>(tools.decide(call(name, input), Settings()), "$name $input")
    }

    @Test
    fun `asking for what is already set is reported as no change`() {
        assertIs<ToolOutcome.Reject>(tools.decide(call("set_ad_handling", """{"app":null,"action":"soften","soften_db":8}"""), Settings()))
    }

    /** Whatever the model sends, a change that is made without asking never lets more sound through. */
    @Test
    fun `no call can weaken protection without agreement`() {
        val random = Random(99)
        var made = 0
        repeat(20_000) {
            val spec = tools.specs.random(random)
            val properties = spec.inputSchema.getValue("properties").jsonObject
            val input = JsonObject(properties.mapValues { (name, schema) -> random.valueFor(name, schema.jsonObject) })
            val before = random.settings()
            when (val outcome = tools.decide(ToolCall("x", spec.name, input), before)) {
                is ToolOutcome.Apply -> {
                    made++
                    assertFalse(before.isWeakenedBy(outcome.change.applyTo(before)), "$spec $input from $before")
                }
                is ToolOutcome.AskFirst -> assertTrue(before.isWeakenedBy(outcome.change.applyTo(before)))
                is ToolOutcome.Reject -> Unit
            }
        }
        assertTrue(made > 2_000, "the test only means something if many calls got through: $made")
    }

    @Test
    fun `schemas keep to what strict tool use accepts`() {
        val allowed = setOf("type", "properties", "required", "additionalProperties", "description", "enum", "anyOf")
        fun check(schema: JsonObject, where: String) {
            assertTrue(allowed.containsAll(schema.keys), "$where uses ${schema.keys - allowed}")
            schema["anyOf"]?.jsonArray?.forEach { check(it.jsonObject, where) }
            schema["properties"]?.jsonObject?.let { properties ->
                assertEquals(properties.keys, schema.getValue("required").jsonArray.map { it.jsonPrimitive.content }.toSet(), where)
                assertFalse(schema.getValue("additionalProperties").jsonPrimitive.boolean, where)
                properties.forEach { (name, property) -> check(property.jsonObject, "$where.$name") }
            }
        }
        for (spec in tools.specs) check(spec.inputSchema, spec.name)
    }

    private fun Random.valueFor(name: String, schema: JsonObject): JsonElement {
        if (nextInt(12) == 0) return listOf(JsonPrimitive("nonsense"), JsonPrimitive(-7), JsonPrimitive(1e9), JsonArray(emptyList()), JsonObject(emptyMap())).random(this)
        if (nextInt(3) == 0) return JsonNull
        val options = (schema["enum"] ?: (schema["anyOf"] as? JsonArray)?.first()?.jsonObject?.get("enum"))?.jsonArray
        return when {
            options != null -> options.random(this)
            name == "app" -> JsonPrimitive(listOf("YouTube", "Prime Video", "Unheard Of").random(this))
            name == "start" || name == "end" -> JsonPrimitive("%02d:%02d".format(nextInt(24), nextInt(60)))
            name == "translate_to" -> JsonPrimitive(listOf("es", "off", "fr-CA").random(this))
            name == "size_percent" -> JsonPrimitive(nextInt(60, 220))
            "boolean" in schema.getValue("type").toString() -> JsonPrimitive(nextBoolean())
            else -> JsonPrimitive(nextInt(0, 14))
        }
    }

    private fun Random.settings() = Settings(
        protection = Settings().protection.copy(strength = Strength.entries.random(this), extraCareDb = nextInt(6).toDouble(), liftQuietSpeechDb = nextInt(9).toDouble()),
        ads = AdHandling(AdAction.entries.random(this), nextInt(14).toDouble()),
        quietHours = QuietHours(nextBoolean(), nextInt(1440), nextInt(1440), nextInt(8).toDouble()),
        apps = if (nextBoolean()) emptyMap() else mapOf(youtube.packageName to AppRule(Strength.entries.random(this), nextInt(8).toDouble(), null, nextInt(14).toDouble())),
    )
}
