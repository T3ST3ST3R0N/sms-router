package io.github.t3st3st3r0n.smsrouter.send

import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.Destination

/** Show before confirming a destination in the editor or import preview. */
fun Destination.transportWarning(): Int? =
    if (url.startsWith("http://", ignoreCase = true)) R.string.http_warning else null
