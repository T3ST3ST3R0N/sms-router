# Setup links

A setup link holds destinations and rules for SMS Router. Any service can make one, as a link or a QR code, so that its users do not have to type the setup by hand. The app shows what the link contains and adds it only after the user agrees. It never changes or replaces existing items. To scan in the app, tap **+** on Home and choose **Scan QR code**. The app decodes the setup link locally and shows the review screen. A panel that wants to show a code can follow [panel-setup.md](panel-setup.md).

This page describes version 1. A file exported by the app contains the same link as text.

## A minimal example

This forwards every SMS to one webhook, except messages that look like one-time codes:

```json
{
  "destinations": [
    {
      "id": "d1",
      "name": "Example",
      "url": "https://example.com/hook",
      "auth": {"type": "bearer", "token": "fake-token"}
    }
  ],
  "rules": [
    {
      "id": "r1",
      "name": "All messages",
      "condition": {"type": "all", "items": []},
      "destinationIds": ["d1"]
    }
  ]
}
```

The server receives `POST /hook` with `Authorization: Bearer fake-token` and the body `{"text":"<the message>"}`.

As a link:

```
https://t3st3st3r0n.github.io/sms-router/setup#v1.TY-7DsIwDEV_BXkOVKzZGBj4BpTBNIZGzaNKHAlU5d9x1CWb7_Hj-u5gqbCLyC7FAvq5g7OgwV5BQcRAUt-_GDZPAmr2ohfmrehpooNf5hSmJaVVBrDyAnoH_m1980WYKQvntFIU8MaVzodozSjI1dPgmgfXm_enQKXgRyYUzCla158czqP30nFMod8wTY1hHrbDHsQ00_4
```

## Making a link

1. Write the JSON as UTF-8.
2. Compress it with raw deflate (RFC 1951, without a zlib or gzip header).
3. Encode the result as base64url without `=` padding.
4. Put one of these before it:
   - `https://t3st3st3r0n.github.io/sms-router/setup#v1.` for people. The [setup page](https://t3st3st3r0n.github.io/sms-router/setup) opens the app when the user taps the button.
   - `smsrouter://setup/v1.` opens the app directly, and does nothing on a phone without it.

In Python, with only the standard library:

```python
import base64, json, zlib

def setup_link(config):
    data = json.dumps(config, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    deflate = zlib.compressobj(9, zlib.DEFLATED, -15)  # -15 means raw deflate
    packed = deflate.compress(data) + deflate.flush()
    text = base64.urlsafe_b64encode(packed).decode("ascii").rstrip("=")
    return "https://t3st3st3r0n.github.io/sms-router/setup#v1." + text
```

Limits for one link:

- 65,536 characters, and 65,536 bytes of unpacked JSON
- 50 destinations and 100 rules
- 500 conditions in all rules together, where each `all`, `any` and `none` counts too
- 50 `regex` conditions in all rules together, each with at most 1,000 characters (UTF-16 units)

Later versions of the app may raise these limits, but never lower them.

For a QR code, shorter is better: aim for under 500 characters, and test it with a real phone. Leave out fields that have their default value. A QR code can hold at most 2,953 characters of this kind, and codes near that size are hard to scan.

## Security

- **A link can hold secrets**, such as tokens and secret addresses. Compression is not encryption: anyone who sees the link or QR code can read them. Treat it like a password. Make one for each user, with a token you can cancel, and do not post it in public.
- Browsers do not send the part after `#` to the web server. It can still stay in the browser history and in the chat where the link was sent.
- Before you accept a link, check the hosts and rules the app shows. It always shows the real host, whatever the `preset` says. Accept only links from people or services you trust, because the owner of the host receives your messages.
- The user can export without secrets. Then addresses keep only scheme, host and port, and header values, tokens, logins and passwords are empty. **Body templates, names and rules stay**, with everything written in them, such as a chat id, an ntfy topic, a key typed into the body, or phone numbers in conditions.

## Fields

A field without a default is required. An optional field may also be `null`, which means the default. **Check your spelling: the app ignores fields it does not know.** A misspelled optional field then has its default value, which can forward more than you intended. For example, with `texttemplate` instead of `textTemplate` the whole message is sent. Names and words are case sensitive, numbers are integers written without a decimal point, and an object must not repeat a key.

Some characters could mislead the user who reviews the link, so these fields are strict:

- Names and addresses must not contain control characters, line breaks or characters that change the text direction (U+061C, U+200E, U+200F, U+202A to U+202E, U+2066 to U+2069). Names must not be blank.
- The host of an address or proxy is a name made of letters and digits of any script, `.`, `-` and `_`, or an IP address. An IPv6 address needs brackets in `url`, and may have them in `proxy`. The form that ends in an IPv4 address, such as `[::ffff:192.0.2.1]`, is refused: write it in hex, as `[::ffff:c000:201]`.
- Header names allow only ASCII letters, digits and ``!#$%&'*+-.^_`|~``.
- Package names allow only ASCII letters, digits, `_` and `.`.

**Top level**

| Field | Default | Meaning |
| --- | --- | --- |
| `destinations` | `[]` | List of destinations |
| `rules` | `[]` | List of rules, checked in this order |

**Destination**

| Field | Default | Meaning |
| --- | --- | --- |
| `id` | | Any text that is not blank, used by `destinationIds`. Different for each destination. The app replaces it with its own. |
| `name` | | Shown to the user |
| `url` | | `http` or `https` address. The host cannot contain a variable. Write a space as `%20`, and `@` after the host as `%40`. |
| `method` | `"POST"` | `GET`, `POST`, `PUT`, `PATCH`, `DELETE` or `HEAD`. `GET` and `HEAD` send no body. |
| `headers` | `[]` | List of `{"name": ..., "value": ...}` |
| `auth` | `{"type": "none"}` | See below |
| `body` | JSON `{"text":"{{text}}"}` | See below |
| `success` | `"200-299"` | Status codes that mean the message was accepted: codes and ranges with commas between them |
| `finalFailure` | `"400"` | Status codes after which the app does not try again |
| `timeoutSec` | `30` | 1 to 120 |
| `proxy` | none | `{"type": ..., "host": ..., "port": ...}` with the type `http` or `socks5`, and optional `user` and `password` |
| `maxText` | none | Longest `{{text}}` in UTF-16 units. Longer text is cut. |
| `preset` | `"webhook"` | The form the app shows: `webhook`, `telegram`, `ntfy`, `discord` or `slack`. It does not set the address or the body. `slack` also escapes `&`, `<` and `>` in inserted text. |
| `incomplete` | `false` | `true` if secrets were left out. The app asks for them before it uses the destination. |

`auth` is one of:

- `{"type": "none"}`
- `{"type": "bearer", "token": ...}`
- `{"type": "basic", "user": ..., "password": ...}`
- `{"type": "hmac", "secret": ..., "header": ...}` puts `sha256=` and the hex HMAC-SHA256 of the body in the header. The default header is `X-Signature`.

`body` is one of:

- `{"type": "json", "template": ...}`. The template is JSON **written as a string**, such as `"{\"text\":\"{{text}}\"}"`. Variables work inside its string values, and the app escapes what it inserts.
- `{"type": "form", "fields": [{"name": ..., "value": ...}]}`
- `{"type": "text", "template": ...}`

Variables for the address, header values and body: `{{text}}` (the result of the rule's `textTemplate`), `{{body}}`, `{{sender}}`, `{{contact}}`, `{{sim}}`, `{{simSlot}}`, `{{sentAt}}`, `{{receivedAt}}`, `{{sentAtMs}}`, `{{receivedAtMs}}`, `{{id}}`, `{{device}}`, `{{app}}` and `{{title}}`.

Review each destination before adding it. A destination can use the rule output ({{text}}) or send the original message ({{body}}) and other fields directly in the address, headers or body. Changing the rule template alone cannot hide those direct fields.

**Rule**

| Field | Default | Meaning |
| --- | --- | --- |
| `id` | | Any text that is not blank, different for each rule. The app replaces it with its own. |
| `name` | | Shown to the user |
| `condition` | | See below |
| `destinationIds` | | At least one `id` from `destinations`, none of them twice |
| `enabled` | `true` | |
| `source` | `"sms"` | `sms` or `notification` |
| `textTemplate` | `"{{body}}"` | Makes `{{text}}`. All other variables work here. |
| `stopAfterMatch` | `false` | `true` skips the rules after this one when it matches |
| `skipCodes` | `true` | Does not forward messages that look like one-time codes |

**Condition**

| Type | Other fields | Matches |
| --- | --- | --- |
| `sender` | `op`, `value` | The number or the contact name |
| `body` | `op`, `value` | The message text |
| `sim` | `slot` | The SIM slot, 0 to 3. The first slot is 0. |
| `time` | `fromMinute`, `toMinute` | Minutes since midnight, 0 to 1439. The end is not included. The range may cross midnight, and two equal values mean the whole day. Uses the arrival time in the phone's time zone. |
| `weekdays` | `days` | List of `monday` to `sunday`. Uses the arrival time in the phone's time zone. |
| `app` | `package` | Notifications of the app with this package name |
| `all`, `any`, `none` | `items` | All, at least one, or none of the conditions in the list. |

**Some conditions match every message**, so use them only if you mean it: an empty `all`, an empty `none`, `contains` or `regex` with an empty `value`, and `time` with two equal values. An empty `any` and an empty `days` list match nothing, so inside `none` they have the opposite effect.

`op` is `exact`, `contains`, `excludes` (does not contain) or `regex`. Only `regex` can be case sensitive, and it finds the pattern anywhere in the text. Patterns use the Java syntax as Android implements it (`java.util.regex.Pattern`). If Android cannot compile a pattern, the app refuses the whole link. These rules are only for `sender`:

- `excludes` matches only if neither the number nor the name contains the value. The other operators need just one of the two to match.
- Spaces and dashes in phone numbers are ignored, and Persian, Arabic and other digits count as 0-9. `regex` is the exception: it sees the sender exactly as received.
- The country code is not added or removed: `+989120000000` and `09120000000` are different.

Groups can be nested 5 deep.

A `notification` rule must always be limited to named apps: by an `app` condition alone, inside `all`, or in every item of `any`.

## Compatibility

- Fields the app does not know are ignored. Unknown types and words are refused, because a condition that is silently dropped would forward more than intended.
- Version 1 names, words and defaults never change. A new field will never narrow what a rule forwards, since older apps would ignore it. Such a change gets a new type or a new version.
- The app refuses a link if anything in it is wrong. It never accepts a part of it.
