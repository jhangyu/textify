package us.jhangy.textify

/*
 * Pure Hy-MT rules: prompt, language names, output cleanup, shared by Hy-MT2 and Hy-MT3 (they differ only in the
 * language table). No Android or LiteRT-LM imports, so they run on the JVM test runner; the specs in LlmModels.kt
 * hand them to the engine (Llm.kt).
 */
private val HY_MT2_NAMES = mapOf(
    "zh" to "Chinese", "en" to "English", "fr" to "French", "pt" to "Portuguese", "es" to "Spanish",
    "ja" to "Japanese", "tr" to "Turkish", "ru" to "Russian", "ar" to "Arabic", "ko" to "Korean",
    "th" to "Thai", "it" to "Italian", "de" to "German", "vi" to "Vietnamese", "ms" to "Malay",
    "id" to "Indonesian", "tl" to "Filipino", "hi" to "Hindi", "pl" to "Polish", "cs" to "Czech",
    "nl" to "Dutch", "km" to "Khmer", "my" to "Burmese", "fa" to "Persian", "gu" to "Gujarati",
    "ur" to "Urdu", "te" to "Telugu", "mr" to "Marathi", "he" to "Hebrew", "bn" to "Bengali",
    "ta" to "Tamil", "uk" to "Ukrainian", "bo" to "Tibetan", "kk" to "Kazakh", "mn" to "Mongolian",
    "ug" to "Uyghur",
)

/** Hy-MT3 = the Hy-MT2 table (Kazakh and Mongolian renamed by script) plus its extra languages, 102 in all. */
private val HY_MT3_NAMES = HY_MT2_NAMES + mapOf(
    "kk" to "Arabic Kazakh", "mn" to "Traditional Mongolian", "yue" to "Cantonese",
    "el" to "Greek", "cy" to "Welsh", "si" to "Sinhala", "ro" to "Romanian", "ca" to "Catalan",
    "pa" to "Punjabi", "hu" to "Hungarian", "gl" to "Galician", "sd" to "Sindhi", "bg" to "Bulgarian",
    "eu" to "Basque", "as" to "Assamese", "sr" to "Serbian", "af" to "Afrikaans", "or" to "Odia",
    "hr" to "Croatian", "lb" to "Luxembourgish", "kn" to "Kannada", "sk" to "Slovak", "mt" to "Maltese",
    "ml" to "Malayalam", "sl" to "Slovenian", "eo" to "Esperanto", "sa" to "Sanskrit", "sq" to "Albanian",
    "yi" to "Yiddish", "lo" to "Lao", "mk" to "Macedonian", "hy" to "Armenian", "jv" to "Javanese",
    "be" to "Belarusian", "ka" to "Georgian", "su" to "Sundanese", "lt" to "Lithuanian", "az" to "Azerbaijani",
    "ceb" to "Cebuano", "lv" to "Latvian", "uz" to "Uzbek", "war" to "Waray", "et" to "Estonian",
    "ky" to "Kyrgyz", "sw" to "Swahili", "fi" to "Finnish", "tk" to "Turkmen", "am" to "Amharic",
    "sv" to "Swedish", "tg" to "Tajik", "so" to "Somali", "da" to "Danish", "tt" to "Tatar",
    "mg" to "Malagasy", "nb" to "Norwegian", "no" to "Norwegian", "ba" to "Bashkir", "ht" to "Haitian Creole",
    "nn" to "Norwegian Nynorsk", "ku" to "Kurdish", "is" to "Icelandic", "ckb" to "Central Kurdish",
    "ga" to "Irish", "ps" to "Pashto", "gd" to "Scottish Gaelic", "ne" to "Nepali",
    "kk-Cyrl" to "Cyrillic Kazakh", "mn-Cyrl" to "Cyrillic Mongolian",
)   // ponytail: "no" is the language-id tag the app uses for the card's "nb" (Norwegian)

/** Hy-MT rules over one language table [names] (language code -> English name from the model card). */
internal class HyMtRules(private val names: Map<String, String>) {
    val codes: Set<String> get() = names.keys

    fun supports(code: String): Boolean = code in names

    /** Target name for the prompt; both Chinese targets name their script (the model card lists "Traditional Chinese" as zh-TR). */
    fun targetName(target: TargetLang): String? = when (target.key) {
        TargetLang.ZH_HANT -> "Traditional Chinese"
        TargetLang.ZH_HANS -> "Simplified Chinese"   // ponytail: the card names plain "Chinese"; stating the script keeps Hans output from drifting to Hant
        else -> names[target.code]
    }

    /** Official default-translation prompt (English variant, no system prompt). Null = target not in this model's table. */
    fun prompt(text: String, target: TargetLang): String? {
        val name = targetName(target) ?: return null
        return "Translate the following text into $name. Note that you should only output the translated result without any additional explanation:\n\n$text"
    }

    /** Trims, drops special tokens and a stray echo of the instruction (up to its blank line). Null = nothing left. */
    fun clean(raw: String): String? {
        var s = raw.replace(specialToken, "").trim()
        if (s.startsWith(ECHO)) s = s.substringAfter("\n\n", "").trim()
        return s.ifEmpty { null }
    }

    private companion object {
        val specialToken = Regex("<[|｜][^<>]{1,40}[|｜]>")
        const val ECHO = "Translate the following text into"
    }
}

internal val HY_MT2_RULES = HyMtRules(HY_MT2_NAMES)
internal val HY_MT3_RULES = HyMtRules(HY_MT3_NAMES)
