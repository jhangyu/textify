package us.jhangy.textify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslateRulesTest {

    private val hant = TargetLang.of(TargetLang.ZH_HANT)
    private val hans = TargetLang.of(TargetLang.ZH_HANS)
    private val en = TargetLang.of("en")

    private fun spec(key: String, supports: (String) -> Boolean = { true }) = ModelSpec(
        key, key, "", "", PinnedFile("repo", "f.litertlm", "rev", 1L), Sampler(1, 1.0, 1.0), emptyMap(), { _, _ -> "" }, { it }, supports,
    )

    private val a = spec("a")
    private val ready = setOf("a")

    @Test
    fun undeterminedIsNotNeeded() {
        assertEquals(Route.NotNeeded, route(UNDETERMINED, hant, a, ready))
    }

    @Test
    fun romanizedTagsAreUndetermined() {
        assertEquals(Route.NotNeeded, route("ja-Latn", hant, a, ready))
        assertEquals(Route.NotNeeded, route("zh-Latn", hant, a, ready))
    }

    @Test
    fun chineseToTraditionalIsOpenCcOnly() {
        assertEquals(Route.OpenCcOnly, route("zh", hant, a, emptySet()))   // needs no model
    }

    @Test
    fun chineseToSimplifiedIsNotNeeded() {
        assertEquals(Route.NotNeeded, route("zh", hans, a, ready))
    }

    @Test
    fun sameLanguageIsNotNeeded() {
        assertEquals(Route.NotNeeded, route("ja", TargetLang.of("ja"), a, ready))
    }

    @Test
    fun supportedPairWithModelDownloadedUsesLlm() {
        assertEquals(Route.Llm("en"), route("en", hant, a, ready))
        assertEquals(Route.Llm("ja"), route("ja", en, a, ready))
    }

    @Test
    fun modelMissingNeedsDownload() {
        assertEquals(Route.NeedsModel, route("ja", hant, a, emptySet()))
        assertEquals(Route.NeedsModel, route("ja", hant, a, setOf("b")))   // another model on disk does not count
    }

    @Test
    fun unsupportedPairIsUnsupportedEvenWithoutModel() {
        val noJa = spec("a") { it != "ja" }
        assertEquals(Route.Unsupported, route("ja", en, noJa, ready))
        assertEquals(Route.Unsupported, route("ja", en, noJa, emptySet()))
        assertEquals(Route.Unsupported, route("en", TargetLang.of("fr"), spec("a") { it != "fr" }, ready))
    }

    @Test
    fun unchangedOpenCcOutputIsNotNeeded() {
        val traditional = "好，我週五晚上到。"
        assertEquals(ParagraphState.NotNeeded, openCcOnlyResult(traditional, OpenCc.toTaiwan(traditional)))
        assertEquals(ParagraphState.Done("使用網際網路", "zh"), openCcOnlyResult("使用互联网", OpenCc.toTaiwan("使用互联网")))
    }

    @Test
    fun flattenJoinsLines() {
        assertEquals("Heads up: the museum", flatten("Heads up:\nthe museum", null))
        assertEquals("Heads up: the museum", flatten("Heads up:\nthe museum", "en"))
        assertEquals("我已經把行程表更新", flatten("我已經把\n行程表更新", "zh"))
        assertEquals("チェックインは15時から", flatten("チェックインは\n15時から", "ja"))
        assertEquals("내일 아침", flatten("내일\n아침", "ko"))
    }

    @Test
    fun targetKeysCoverStoredKeysAndAreUnique() {
        val keys = TargetLang.keys
        assertEquals(listOf("zh-Hant", "zh-Hans", "en", "ja", "ko"), keys.take(5))
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(keys.drop(5), keys.drop(5).sorted())
        // TranslateLanguage.getAllLanguages() of translate-17.0.3 (59 codes), zh split into zh-Hant / zh-Hans; every one stays a target
        val offered = ("af ar be bg bn ca cs cy da de el en eo es et fa fi fr ga gl gu he hi hr ht hu id is it ja ka kn ko lt lv mk mr ms mt " +
            "nl no pl pt ro ru sk sl sq sv sw ta te th tl tr uk ur vi zh").split(' ')
        assertEquals(59, offered.size)
        assertTrue(keys.containsAll(offered - "zh" + listOf("zh-Hant", "zh-Hans")))
        // every Hy-MT3 language is a target (zh is two targets, nb is stored as no, the script variants are not separate targets)
        assertTrue(keys.containsAll(HY_MT3_RULES.codes - setOf("zh", "nb", "kk-Cyrl", "mn-Cyrl")))
    }

    @Test
    fun targetListFollowsDownloadedModels() {
        val hy2 = modelOf("hymt2")
        val hy3 = modelOf("hymt3")
        val hy3Only = HY_MT3_RULES.codes - HY_MT2_RULES.codes
        val with2 = offeredTargets(setOf("hymt2"), hy3)   // active model is not downloaded: it does not count
        assertTrue(with2.containsAll(listOf("zh-Hant", "zh-Hans", "en", "ja", "ko")))
        assertTrue(with2.none { TargetLang.of(it).code in hy3Only })
        val with3 = offeredTargets(setOf("hymt2", "hymt3"), hy2)
        assertTrue(with3.containsAll(listOf("sw", "ro", "yue", "af")))
        assertEquals(TargetLang.keys.filter { TargetLang.of(it).code in HY_MT3_RULES.codes }, offeredTargets(setOf("hymt3"), hy2))
        assertEquals(offeredTargets(emptySet(), hy2), with2)   // nothing on disk: the active model's languages
    }

    @Test
    fun paragraphUsesAnotherDownloadedModelWhenActiveCannot() {
        val hy2 = modelOf("hymt2")
        val hy3 = modelOf("hymt3")
        assertEquals(hy3, pickModel("en", TargetLang.of("sw"), hy2, setOf("hymt2", "hymt3")))
        assertEquals(hy3, pickModel("sw", en, hy2, setOf("hymt3")))
        assertEquals(hy2, pickModel("en", TargetLang.of("sw"), hy2, setOf("hymt2")))   // route then says Unsupported
        assertEquals(hy2, pickModel("ja", en, hy2, setOf("hymt3")))                    // active knows both: stays, route says NeedsModel
        assertEquals(hy3, pickModel("nb", en, hy3, setOf("hymt3")))
    }

    @Test
    fun legacyLanguageIdTagsAreNormalized() {
        val hy = spec("a") { it in setOf("he", "id", "no", "en") }   // knows the modern codes only
        assertEquals(Route.Llm("he"), route("iw", en, hy, ready))
        assertEquals(Route.Llm("id"), route("in", en, hy, ready))
        assertEquals(Route.Llm("no"), route("nb", en, hy, ready))
        assertEquals(Route.NotNeeded, route("iw", TargetLang.of("he"), hy, ready))
    }

    @Test
    fun targetOfKeys() {
        assertEquals(TargetLang("zh-Hant", "zh", true), TargetLang.of("zh-Hant"))
        assertEquals(TargetLang("zh-Hans", "zh", false), TargetLang.of("zh-Hans"))
        assertEquals(TargetLang("fr", "fr", false), TargetLang.of("fr"))
        assertEquals("zh-Hant", TargetLang.DEFAULT)
        assertTrue(TargetLang.DEFAULT in TargetLang.keys)   // Prefs falls back to it for an unknown key
    }

    @Test
    fun chipsButtonAndRetry() {
        assertEquals(Chip.DOWNLOADING, chipFor(ParagraphState.Downloading))
        assertEquals(Chip.WAITING_WIFI, chipFor(ParagraphState.WaitingWifi))
        assertEquals(Chip.UNSUPPORTED, chipFor(ParagraphState.Unsupported))
        assertEquals(Chip.FAILED, chipFor(ParagraphState.Failed))
        assertNull(chipFor(ParagraphState.Translating))
        assertNull(chipFor(ParagraphState.Done("x", "en")))
        assertNull(chipFor(null))
        assertTrue(anyTranslating(listOf(null, ParagraphState.Downloading, ParagraphState.Translating)))
        assertFalse(anyTranslating(listOf(ParagraphState.Downloading, ParagraphState.Done("x", "en"))))
        assertTrue(needsRun(null))
        assertTrue(needsRun(ParagraphState.WaitingWifi))
        assertTrue(needsRun(ParagraphState.Failed))
        assertTrue(needsRun(ParagraphState.Downloading))   // the next press translates once the model is there
        assertFalse(needsRun(ParagraphState.Translating))
        assertFalse(needsRun(ParagraphState.NotNeeded))
        assertFalse(needsRun(ParagraphState.Done("x", "en")))
    }
}
