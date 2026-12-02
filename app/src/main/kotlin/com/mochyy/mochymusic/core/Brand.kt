package com.mochyy.mochymusic.core

/**
 * Every link in the app that points outward, in one place.
 *
 * A blank value means "this build has nowhere to send you": the row, pill or button that
 * would use it hides itself instead of opening somebody else's page. Fill a value in and
 * its surface comes back on the next build — nothing else has to change.
 *
 * Attribution links (the GPL licence text, the upstream projects this app is built on) do
 * not live here. Those stay pointing at their real homes, because crediting them is the
 * whole point of a fork.
 */
object Brand {
    /** the maintainer's name. blank hides the "meet the developer" section entirely */
    const val Developer = ""

    /** where this build's source lives. blank turns off the "star" pill and the presence button */
    const val RepoUrl = ""

    /** the maintainer's own profile page, if any */
    const val ProfileUrl = ""

    const val DiscordUrl = ""
    const val InstagramUrl = ""
    const val ThreadsUrl = ""

    const val KofiUrl = ""
    const val SociaBuzzUrl = ""
    const val BuyMeACoffeeUrl = ""

    /** true when at least one donation service is configured */
    val hasDonations: Boolean
        get() = KofiUrl.isNotBlank() || SociaBuzzUrl.isNotBlank() || BuyMeACoffeeUrl.isNotBlank()

    /** true when this build has anything at all to show under "actions" */
    val hasActions: Boolean
        get() = hasDonations || RepoUrl.isNotBlank()

    /**
     * Whether this build takes updates from the upstream project's releases.
     *
     * Off, because an upstream APK would install over this one and take the branding and the
     * removed links with it, and the signature check refuses it anyway (this build is signed with
     * its own key). Flip it on only after this build has a release repo of its own — then point
     * [com.mochyy.mochymusic.core.updater.GithubOwner] and
     * [com.mochyy.mochymusic.core.updater.GithubRepo] at that repo first.
     */
    const val UpdatesFromUpstream = false
}
