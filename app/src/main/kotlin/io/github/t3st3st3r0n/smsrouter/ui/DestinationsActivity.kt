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
        action(R.string.add_destination, "add", true) { go(DestinationEditActivity::class.java) }
        async(work = {
            val config = app.config.load()
            val missing = app.config.lostDestinationIds() + config.rules.flatMap { it.destinationIds } +
                app.messages.failures().map { it.destinationId }
            config to (missing.toSet() - config.destinations.map { it.id }.toSet())
        }) { (config, missing) ->
            for (d in config.destinations) card {
                label(d.name, 19, R.color.ink, true)
                label(Mask.url(d.url))
                if (d.id in config.incompleteIds) label(getString(R.string.lost_destination))
                action(R.string.edit_test, d.id) { go(DestinationEditActivity::class.java, d.id) }
            }
            missing.forEachIndexed { index, id ->
                card {
                    heading(R.string.missing_destination)
                    config.rules.filter { id in it.destinationIds }.forEach { label(it.name) }
                    button(getString(R.string.restore, index + 1), id) { go(DestinationEditActivity::class.java, id) }
                }
            }
            ready = true
        }
    }
}
