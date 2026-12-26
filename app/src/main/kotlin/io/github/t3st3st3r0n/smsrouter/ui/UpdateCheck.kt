package io.github.t3st3st3r0n.smsrouter.ui

import java.net.HttpURLConnection
import java.net.URL

internal enum class UpdateState { NEWER, CURRENT, EMPTY, UNAVAILABLE }

internal data class UpdateResult(val state: UpdateState, val version: String? = null) {
    val page: String? get() = null
}

internal object UpdateCheck {
    var open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }

    fun check(installed: String): UpdateResult = UpdateResult(UpdateState.UNAVAILABLE)
}
