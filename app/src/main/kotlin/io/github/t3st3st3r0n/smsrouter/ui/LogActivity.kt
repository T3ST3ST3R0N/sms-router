package io.github.t3st3st3r0n.smsrouter.ui

import android.widget.Button
import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.data.MessageStore
import io.github.t3st3st3r0n.smsrouter.health.Health
import io.github.t3st3st3r0n.smsrouter.send.Pipeline

class LogActivity : DeliveryList() {
    private fun retryWaiting(id: Long, index: Int) {
        lateinit var retry: Button
        retry = action(R.string.retry_now, "retryWaiting$index") {
            retry.isEnabled = false
            retry.setText(R.string.retrying)
            async(network = true, work = {
                runCatching<Unit> { if (app.messages.retryNow(id)) Pipeline.runNow(app) }
            }) { result ->
                if (result.isSuccess) render()
                else {
                    retry.isEnabled = true
                    retry.setText(R.string.retry_now)
                    problem(R.string.cannot_complete)
                }
            }
        }
    }

    override fun render() {
        startPage(R.string.log)
        async(work = {
            app.activityLog(false).events to app.config.load().destinations.associate { it.id to it.name }
        }) { (events, names) ->
            messageRows(events, names, ::retryWaiting) { failure, index ->
                gap(8)
                row {
                    action(R.string.retry, "retry$index", true) {
                        val retry = {
                            async(network = true, work = {
                                app.messages.sendAgain(failure.id)
                                Pipeline.runNow(app)
                            }) { render() }
                        }
                        if (failure.result == MessageStore.RULE) confirm(getString(R.string.unchecked_warning), retry)
                        else retry()
                    }.flex(1.5f)
                    gap(20)
                    action(R.string.delete, "discard$index") {
                        confirm(getString(R.string.confirm_discard)) {
                            async(work = {
                                app.messages.discardFailure(failure.id)
                                Health.refresh(app)
                            }) { render() }
                        }
                    }.flex().setTextColor(getColor(R.color.danger))
                }
            }
            ready = true
        }
    }
}
