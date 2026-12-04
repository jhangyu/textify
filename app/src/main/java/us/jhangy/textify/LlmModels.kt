package us.jhangy.textify

/*
 * Pure per-model specs for the on-device translation LLMs. No Android or LiteRT-LM imports, so they run on the JVM
 * test runner; Llm.kt is the one engine that runs whichever spec is active.
 */

/** Sampling settings for every conversation of a model. */
data class Sampler(val topK: Int, val topP: Double, val temperature: Double)

/**
 * One downloadable `.litertlm` model ([pinned]: revision + exact size, see [PinnedFile]). [key] is what Prefs stores; [title]/[badge]/[glyph] are the Settings row.
 * [context] = chat-template variables passed with every message (e.g. enable_thinking=false).
 * [fp32Activations] = run the GPU with fp32 activations (the runtime default is fp16, which garbles some models).
 */
class ModelSpec(
    val key: String,
    val title: String,
    val badge: String,
    val glyph: String,
    val pinned: PinnedFile,
    val sampler: Sampler,
    val context: Map<String, Any>,
    val prompt: (String, TargetLang) -> String?,
    val clean: (String) -> String?,
    val supports: (String) -> Boolean,
) {
    val files: List<PinnedFile> get() = listOf(pinned)
    val size: Long get() = pinned.size
}

/** General chat models: no thinking. Every language is offered; an unnamed target gets a null prompt -> Failed. */
private val CHAT_CONTEXT: Map<String, Any> = mapOf("enable_thinking" to false)

/** Every selectable translation LLM, in Settings row order; the first is the default active model. */
val MODELS: List<ModelSpec> = listOf(
    ModelSpec(
        key = "hymt2", title = "Hy-MT2", badge = "1.8B", glyph = "Hy",
        pinned = PinnedFile("litert-community/Hy-MT2-1.8B", "Hy-MT2-1.8B_int8.litertlm", "1ac9676f3d10c7f64835eb83026e6df2ec343d1f", 1_827_026_224L),
        sampler = Sampler(topK = 20, topP = 0.6, temperature = 0.7),   // Hy-MT2 model card
        context = emptyMap(),
        prompt = HY_MT2_RULES::prompt, clean = HY_MT2_RULES::clean, supports = HY_MT2_RULES::supports,
    ),
    ModelSpec(
        key = "hymt3", title = "Hy-MT3", badge = "1.8B", glyph = "Hy",
        pinned = PinnedFile("litert-community/Hy-MT3-1.8B", "Hy-MT3-1.8B_int8.litertlm", "e5979123dc5c341fe7a1247585aa62109ee3b92b", 1_827_115_008L),
        sampler = Sampler(topK = 20, topP = 0.6, temperature = 0.7),   // Hy-MT3 model card (it also lists repetition_penalty 1.05, which SamplerConfig does not expose)
        context = emptyMap(),
        prompt = HY_MT3_RULES::prompt, clean = HY_MT3_RULES::clean, supports = HY_MT3_RULES::supports,
    ),
    // Generic file, the one the model README benchmarks on GPU (docs/logs/2026-10-11/gemma-pin.md).
    ModelSpec(
        key = "gemma", title = "Gemma 4", badge = "E2B", glyph = "G",
        pinned = PinnedFile("litert-community/gemma-4-E2B-it-litert-lm", "gemma-4-E2B-it.litertlm", "b3ca0d2f076785a8f4b2219ddbd2bdb99954eae1", 2_588_147_712L),
        sampler = Sampler(topK = 10, topP = 0.95, temperature = 0.3),  // ponytail: README gives none; low temperature for translation
        context = CHAT_CONTEXT,
        prompt = ChatRules::prompt, clean = ChatRules::clean, supports = { true },
    ),
)

/** Spec for a stored key; unknown or missing -> the first model. */
fun modelOf(key: String?): ModelSpec = MODELS.firstOrNull { it.key == key } ?: MODELS.first()
