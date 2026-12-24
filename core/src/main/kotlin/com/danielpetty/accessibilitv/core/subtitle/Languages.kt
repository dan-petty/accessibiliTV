package com.danielpetty.accessibilitv.core.subtitle

import java.util.Locale

/** A language to choose for subtitles. The [tag] is what the programs in the home and the language models know it by. */
class Language(val tag: String, val name: String)

/** What the speech model for the computer in the home was made for. Language models translate into any of these. */
val LANGUAGES: List<Language> = listOf(
    Language("ar-AR", "Arabic"),
    Language("bg-BG", "Bulgarian"),
    Language("zh-CN", "Chinese"),
    Language("hr-HR", "Croatian"),
    Language("cs-CZ", "Czech"),
    Language("da-DK", "Danish"),
    Language("nl-NL", "Dutch"),
    Language("en-GB", "English (UK)"),
    Language("en-US", "English (US)"),
    Language("et-EE", "Estonian"),
    Language("fi-FI", "Finnish"),
    Language("fr-FR", "French"),
    Language("fr-CA", "French (Canada)"),
    Language("de-DE", "German"),
    Language("hi-IN", "Hindi"),
    Language("hu-HU", "Hungarian"),
    Language("it-IT", "Italian"),
    Language("ja-JP", "Japanese"),
    Language("ko-KR", "Korean"),
    Language("nb-NO", "Norwegian"),
    Language("pl-PL", "Polish"),
    Language("pt-BR", "Portuguese (Brazil)"),
    Language("pt-PT", "Portuguese (Portugal)"),
    Language("ro-RO", "Romanian"),
    Language("ru-RU", "Russian"),
    Language("sk-SK", "Slovak"),
    Language("es-US", "Spanish (Americas)"),
    Language("es-ES", "Spanish (Spain)"),
    Language("sv-SE", "Swedish"),
    Language("tr-TR", "Turkish"),
    Language("uk-UA", "Ukrainian"),
    Language("vi-VN", "Vietnamese"),
)

/** The name of any language, also of one that is not on the list, because an assistant may have chosen it. */
fun languageName(tag: String): String =
    LANGUAGES.firstOrNull { it.tag.equals(tag, ignoreCase = true) }?.name ?: Locale.forLanguageTag(tag).getDisplayName(Locale.ENGLISH).ifBlank { tag }
