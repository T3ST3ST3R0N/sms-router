package io.github.t3st3st3r0n.smsrouter.ui

import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.data.LogLine
import io.github.t3st3st3r0n.smsrouter.data.MessageStore
import io.github.t3st3st3r0n.smsrouter.send.Pipeline
import java.text.DateFormat
import java.util.Date

class LogActivity : Screen() {
    override fun render() {
        startPage(R.string.log)
        async(work = {
            Triple(app.messages.failures(), app.messages.log(100), app.config.load().destinations.associateBy { it.id })
        }) { (failed, lines, destinations) ->
            failed.forEachIndexed { index, failure ->
                val id = failure.id
                val result = failure.result
                card {
                    heading(R.string.failed)
                    label(isolated(failure.sender), 17, R.color.ink, true)
                    label(DateFormat.getDateTimeInstance().format(Date(failure.receivedAt)))
                    destinations[failure.destinationId]?.let { label(it.name) }
                    label(reason(result))
                    action(R.string.retry, "retry$index", true) {
                        val retry = {
                            async(network = true, work = {
                                app.messages.sendAgain(id)
                                Pipeline.runNow(app)
                            }) { render() }
                        }
                        if (result == MessageStore.RULE) confirm(getString(R.string.unchecked_warning), retry)
                        else retry()
                    }
                    action(R.string.discard, "discard$index") {
                        confirm(getString(R.string.confirm_discard)) {
                            async(work = {
                                app.messages.discardFailure(id)
                                io.github.t3st3st3r0n.smsrouter.health.Health.refresh(app)
                            }) { render() }
                        }
                    }
                }
            }
            if (lines.isEmpty()) label(getString(R.string.empty_log))
            for (line in lines) card {
                heading(when (line.kind) {
                    LogLine.ERROR -> R.string.rule_issue
                    LogLine.SKIPPED_CODE -> R.string.skipped
                    LogLine.SENT -> R.string.sent
                    LogLine.RETRY -> R.string.waiting
                    else -> R.string.failed
                })
                label(isolated(line.sender), 15, R.color.ink)
                label(DateFormat.getDateTimeInstance().format(Date(line.at)))
                label(when (line.kind) {
                    LogLine.ERROR -> getString(R.string.rule_issue_detail, line.detail.substringBeforeLast(": Regex")
                        .substringBeforeLast(": Bad regex"), traceError(line.detail))
                    LogLine.SKIPPED_CODE -> line.detail
                    else -> reason(line.detail)
                })
            }
            ready = true
        }
    }
}
