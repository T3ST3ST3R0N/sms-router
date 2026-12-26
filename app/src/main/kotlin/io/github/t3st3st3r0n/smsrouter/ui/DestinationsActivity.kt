package io.github.t3st3st3r0n.smsrouter.ui

import io.github.t3st3st3r0n.smsrouter.R
import io.github.t3st3st3r0n.smsrouter.core.Mask

class DestinationsActivity : Screen() {
    override fun onResume() {
        super.onResume()
        if (ready) render()
    }

    override fun render() {
        startPage(R.string.destinations)
        if (itemId == "test") label(getString(R.string.send_test_hint))
        addButton(R.string.add_destination) { go(DestinationEditActivity::class.java) }
        async(work = {
            val config = app.config.load()
            val failures = app.messages.failures().groupBy { it.destinationId }
            val missing = app.config.lostDestinationIds() + config.rules.flatMap { it.destinationIds } + failures.keys
            Triple(config, missing.toSet() - config.destinations.map { it.id }.toSet(), failures)
        }) { (config, missing, failures) ->
            missing.forEachIndexed { index, id ->
                card {
                    heading(R.string.missing_destination)
                    config.rules.filter { id in it.destinationIds }.forEach { label(it.name) }
                    button(getString(R.string.restore, index + 1), id) { go(DestinationEditActivity::class.java, id) }
                }
            }
            val targets = config.destinations.sortedBy { it.id !in failures && it.id !in config.incompleteIds }
            for (d in targets) card {
                label(d.name, 16, R.color.ink, true)
                label(Mask.url(d.url), 14)
                if (d.id in config.incompleteIds) label(getString(R.string.lost_destination), 14, R.color.danger)
                val failed = failures[d.id].orEmpty()
                if (failed.isNotEmpty()) label(getString(R.string.fail_count, failed.size) + " · " +
                    reason(failed.first().result), 14, R.color.danger)
                row {
                    action(R.string.edit_test, d.id) { go(DestinationEditActivity::class.java, d.id) }.flex()
                    if (failed.isNotEmpty()) action(R.string.review, "review-${d.id}") {
                        go(LogActivity::class.java, d.id)
                    }.flex()
                }
            }
            ready = true
        }
    }
}
