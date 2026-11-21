package io.hermes.android.runtime

/** Portable scopes contain user data only, never installed programs or Android permissions. */
data class BackupSelection(val hermes: Boolean = true) {
    val scopes: List<String> get() = buildList {
        if (hermes) add("hermes")
    }
    val mask get() = if (hermes) 1 else 0
    companion object {
        val ALL_SCOPES = listOf("hermes")
        fun fromMask(mask: Int): BackupSelection {
            require(mask and 1 != 0)
            return BackupSelection(hermes = true)
        }
    }
}
