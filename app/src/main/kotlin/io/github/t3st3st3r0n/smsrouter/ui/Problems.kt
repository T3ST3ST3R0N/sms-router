package io.github.t3st3st3r0n.smsrouter.ui

import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.ProblemKind
import io.github.t3st3st3r0n.smsrouter.data.MessageStore
import io.github.t3st3st3r0n.smsrouter.send.Problem

internal fun ProblemKind.description() = when (this) {
    ProblemKind.BAD_ADDRESS -> R.string.bad_address
    ProblemKind.BAD_METHOD -> R.string.bad_method
    ProblemKind.BAD_HEADER_NAME -> R.string.bad_header
    ProblemKind.BAD_BODY_JSON -> R.string.bad_json
    ProblemKind.BAD_CODE_LIST -> R.string.bad_codes
    ProblemKind.BAD_TIMEOUT -> R.string.bad_timeout
    ProblemKind.BAD_PROXY -> R.string.bad_proxy
    ProblemKind.BAD_MAX_TEXT -> R.string.bad_limit
    ProblemKind.BAD_REGEX -> R.string.bad_regex
    ProblemKind.BAD_SIM_SLOT -> R.string.bad_slot
    ProblemKind.BAD_TIME -> R.string.bad_time
    ProblemKind.TOO_DEEP -> R.string.too_deep
    ProblemKind.NO_DESTINATION -> R.string.no_destination
    ProblemKind.MISSING_DESTINATION -> R.string.missing_destination
    ProblemKind.NO_APP -> R.string.no_app
    ProblemKind.DUPLICATE_ID -> R.string.duplicate
    ProblemKind.BAD_ID -> R.string.bad_id
    ProblemKind.BAD_NAME -> R.string.bad_name
    ProblemKind.BAD_PRESET -> R.string.bad_preset
    ProblemKind.BAD_PACKAGE -> R.string.bad_package
    ProblemKind.TOO_MANY_DESTINATIONS -> R.string.many_destinations
    ProblemKind.TOO_MANY_RULES -> R.string.many_rules
    ProblemKind.TOO_MANY_CONDITIONS -> R.string.many_conditions
    ProblemKind.TOO_MANY_REGEXES -> R.string.many_regex
    ProblemKind.REGEX_TOO_LONG -> R.string.long_regex
}

internal fun Screen.reason(value: String): String {
    val code = value.substringBefore(' ').toIntOrNull()
    if (code != null) return getString(if (value.endsWith(" SHORTENED")) R.string.shortened else R.string.status_code, code)
    return getString(when (value) {
        Problem.OFFLINE.name -> R.string.offline
        Problem.DNS.name -> R.string.dns
        Problem.REFUSED.name -> R.string.refused
        Problem.TIMEOUT.name -> R.string.timed_out
        Problem.CERTIFICATE.name -> R.string.check_clock
        Problem.PROXY.name -> R.string.proxy_problem
        Problem.HTTP_BLOCKED.name -> R.string.http_blocked
        "REQUEST" -> R.string.bad_request
        "DELETED" -> R.string.delivery_deleted
        MessageStore.RULE -> R.string.rule_error
        else -> R.string.other
    })
}

internal fun Screen.traceError(value: String) = getString(when {
    value.endsWith("Regex took too long") -> R.string.regex_timeout
    value.endsWith("Bad regex") -> R.string.bad_regex
    else -> R.string.rule_error
})
