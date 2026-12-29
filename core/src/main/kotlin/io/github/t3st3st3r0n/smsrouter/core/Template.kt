package io.github.t3st3st3r0n.smsrouter.core

internal object Template {
    private val VARIABLE = Regex("""\{\{([A-Za-z]+)\}\}""")

    fun fields(template: String) = VARIABLE.findAll(template).map { it.groupValues[1] }

    /**
     * Replaces each `{{name}}` with its [encode]d value. Unknown names stay as written.
     * This is a single pass, so a variable inside an inserted value is plain text.
     */
    fun render(template: String, values: Map<String, String>, encode: (String) -> String = { it }): String =
        VARIABLE.replace(template) { found -> values[found.groupValues[1]]?.let(encode) ?: found.value }
}
