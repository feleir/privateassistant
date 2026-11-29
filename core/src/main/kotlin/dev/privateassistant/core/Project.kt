package dev.privateassistant.core

/** Where the project lives: one constant for the Wikipedia User-Agent's contact and the app's licences page. */
object Project {
    /**
     * The public repository: its releases carry each APK's Corresponding Source (docs/LICENSING.md §1.3). A project
     * address, never a person's.
     */
    const val REPOSITORY_URL = "https://github.com/feleir/privateassistant"

    /** The page of the release tagged `v<versionName>`, where that build's source and the eSpeak NG source are attached. */
    fun releaseUrl(versionName: String): String = "$REPOSITORY_URL/releases/tag/v$versionName"
}
