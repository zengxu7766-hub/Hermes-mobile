package io.hermes.android

/** Fixed upstream routes retained for direct backend model-settings links. */
internal object AiAccess {
    const val MODEL_SETTINGS_EXTRA = "openModelSettings"
    const val MODEL_SETTINGS_PATH = "/#/providers"
}

internal object HermesWebRoutes {
    const val EXTRA = "hermesRoute"
    val allowed = setOf("providers", "platforms", "extension", "persona")
}
