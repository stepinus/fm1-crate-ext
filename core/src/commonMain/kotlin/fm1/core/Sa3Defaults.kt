package fm1.core

/** Defaults and provider names for the cloud Stable Audio 3 SFX providers (common: settings UI + tools). */
object Sa3Defaults {
    const val PROVIDER_NONE = "none"
    const val PROVIDER_SA3CPP = "sa3cpp"
    const val PROVIDER_FAL = "fal"
    const val BASE_SA3CPP = "http://127.0.0.1:8006"
    const val BASE_FAL = "https://queue.fal.run"
    const val FAL_MODEL_PATH = "fal-ai/stable-audio-3/small/sfx/text-to-audio"
    const val TIMEOUT_MS = 120_000
    val PROVIDERS = listOf(PROVIDER_NONE, PROVIDER_SA3CPP, PROVIDER_FAL)

    fun normalizeProvider(p: String): String {
        val v = p.trim().lowercase()
        return if (v in PROVIDERS) v else PROVIDER_NONE
    }

    fun defaultBase(provider: String): String = when (provider) {
        PROVIDER_SA3CPP -> BASE_SA3CPP
        PROVIDER_FAL -> BASE_FAL
        else -> ""
    }

    fun defaultModel(provider: String): String = when (provider) {
        PROVIDER_FAL -> FAL_MODEL_PATH
        else -> ""
    }
}