package io.github.t3st3st3r0n.smsrouter.core

/**
 * Starting values for known services. Spaces and line breaks around pasted values are removed.
 * The id is empty: give each destination its own before saving it.
 */
object Presets {
    /** [RequestBuilder] escapes inserted values for this preset. */
    internal const val SLACK = "slack"

    /** Every value [Destination.preset] can have. */
    internal val NAMES = setOf("webhook", "telegram", "ntfy", "discord", SLACK)

    fun webhook(url: String): Destination = post("webhook", "Webhook", url.trim(), mapOf("text" to TEXT))

    /** https://core.telegram.org/bots/api#sendmessage */
    fun telegram(token: String, chatId: String): Destination = post(
        "telegram",
        "Telegram",
        "https://api.telegram.org/bot${token.trim()}/sendMessage",
        mapOf("chat_id" to chatId.trim(), "text" to TEXT, "link_preview_options" to mapOf("is_disabled" to true)),
        maxText = 4096,
    )

    /**
     * https://docs.ntfy.sh/publish/#publish-as-json
     *
     * Its limit is 4096 bytes, and one UTF-16 unit takes at most 3.
     */
    fun ntfy(server: String, topic: String): Destination = post(
        "ntfy",
        "ntfy",
        server.trim().trimEnd('/') + "/",
        mapOf("topic" to topic.trim(), "message" to TEXT),
        maxText = 1300,
    )

    /**
     * https://docs.discord.com/developers/resources/webhook#execute-webhook
     *
     * The empty list keeps a message from notifying the channel with "@everyone".
     */
    fun discord(url: String): Destination = post(
        "discord",
        "Discord",
        withWait(url.trim()),
        mapOf("content" to TEXT, "allowed_mentions" to mapOf("parse" to emptyList<String>())),
        maxText = 2000,
    )

    /** https://docs.slack.dev/messaging/sending-messages-using-incoming-webhooks */
    fun slack(url: String): Destination = post(SLACK, "Slack", url.trim(), mapOf("text" to TEXT))

    /** Without `wait=true` Discord reports success even for a message it did not save. */
    private fun withWait(url: String): String {
        val address = url.substringBefore('#')
        val fragment = url.removePrefix(address)
        val others = address.substringAfter('?', "").split('&')
            .filter { it.isNotEmpty() && it.substringBefore('=') != "wait" }
        return address.substringBefore('?') + "?" + (others + "wait=true").joinToString("&") + fragment
    }

    private const val TEXT = "{{text}}"

    private fun post(preset: String, name: String, url: String, json: Map<String, Any>, maxText: Int? = null) =
        Destination(
            id = "",
            name = name,
            preset = preset,
            method = "POST",
            url = url,
            headers = emptyList(),
            auth = Auth.None,
            body = Body.JsonBody(Json.write(json)),
            maxText = maxText,
        )
}
