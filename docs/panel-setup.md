# Setup links and QR codes for a panel

A web panel can fill SMS Router for a user without asking them to type servers and rules. The panel makes a setup link, shows it as a QR code or a button, and the phone does the rest. SMS Router can scan the code directly or accept a pasted link.

The link format is version 1, described in [setup-link.md](setup-link.md). This page is the short path for a panel.

## What the user does

1. Install SMS Router.
2. Tap **+** on Home. Choose **Scan QR code** and allow camera access, or choose **Paste setup link**.
3. Check the hosts and rules and tap **Add to SMS Router**.

Alternatively, use the phone camera or open the link in a browser. On the [setup page](https://t3st3st3r0n.github.io/sms-router/setup), tap **Open in SMS Router**. The part after `#` stays in the browser until the user opens the app or copies the link. It is not sent to the web server.

The app never replaces rules or destinations that are already on the phone. It only adds the new ones, after the user agrees.

If SMS Router is not installed yet, the setup page offers **Get the app**. After installing, the user scans the same QR code again.

## What the panel does

1. Build the JSON for that user. Give each user their own token if the server can cancel tokens.
2. Turn the JSON into a setup link on the server. The token is a secret, so do not build the link in a public page script that other people can read.
3. Show the link as a QR code, and also as a normal link the user can copy.
4. Keep the QR code private. Anyone who can see it can read the token.

Use this address in the QR code and in the button:

```
https://t3st3st3r0n.github.io/sms-router/setup#v1.<data>
```

Do not put `smsrouter://setup/v1.<data>` in a QR code. That form opens the app only when it is already installed, and does nothing on a phone that does not have it.

## Making the link

Write the JSON as UTF-8, compress it with raw deflate, then encode it as base64url without `=` padding. Leave out fields that already have their default value, so the QR code stays small.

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

In Node.js:

```javascript
import { deflateRawSync } from "node:zlib";

export function setupLink(config) {
  const packed = deflateRawSync(Buffer.from(JSON.stringify(config), "utf8"), { level: 9 });
  const text = packed.toString("base64url");
  return "https://t3st3st3r0n.github.io/sms-router/setup#v1." + text;
}
```

Then draw that whole `https` string as a QR code. Aim for under 500 characters. A QR code can hold at most 2,953 characters of this kind, and codes near that size are hard to scan. Test the code with a real phone.

The app refuses a link if anything in it is wrong. It never accepts a part of it. Unknown field names are ignored, so a misspelled optional field keeps its default and can forward more than you meant.

## A simple webhook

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

As a link, and as the text inside the QR code:

```
https://t3st3st3r0n.github.io/sms-router/setup#v1.TY-7DsIwDEV_BXkOVKzZGBj4BpTBNIZGzaNKHAlU5d9x1CWb7_Hj-u5gqbCLyC7FAvq5g7OgwV5BQcRAUt-_GDZPAmr2ohfmrehpooNf5hSmJaVVBrDyAnoH_m1980WYKQvntFIU8MaVzodozSjI1dPgmgfXm_enQKXgRyYUzCla158czqP30nFMod8wTY1hHrbDHsQ00_4
```

## Deposit SMS from one sender

For notices that must not be skipped, turn **Skip one-time codes** off on that rule. The detector is a guess, and a real notice can look like a code. Limit the rule to the sender, and send a message id so the server can ignore a repeat.

```json
{
  "destinations": [
    {
      "id": "d1",
      "name": "Payments",
      "url": "https://example.com/hook",
      "auth": {"type": "bearer", "token": "fake-token"},
      "body": {"type": "json", "template": "{\"id\":\"{{id}}\",\"text\":\"{{text}}\"}"}
    }
  ],
  "rules": [
    {
      "id": "r1",
      "name": "Bank deposits",
      "condition": {"type": "sender", "op": "exact", "value": "BANK"},
      "destinationIds": ["d1"],
      "skipCodes": false
    }
  ]
}
```

```
https://t3st3st3r0n.github.io/sms-router/setup#v1.TZAxT8QwDIX_CvLco2LNBkwICbFfb_A1PjUkjaPGRVdF-e_nFIZu9hfH7z0XsJTFRRTHMYM5F3AWDNgX6CDiTFp_4zZTlKxkXYKCSSRl0_d0xzkFeh557idmrwO4ygSmgGypfb0SLrQoF_YUFdzQ0-mvqR1c2W6H6Z_Msc2SbkVppAxqZwAzQCnO1jpAN-j7Xf5ZKxutUOulg2UNdAixHEK8YfRPlhJntycZOVrXQh_0M0W7u-WknaYbRZtfDOu-4fXrs5k-HOzDNrV2LBXP3qV3ts3ADUOmeqkP
```

The country code is not added or removed: `BANK` matches that sender name, and `+989120000000` does not match `09120000000`.

The server should answer 2xx only when it has stored the message, and 404 for a wrong path. A 200 on a wrong path hides a mistyped address. Return 400 only for a body the server will never accept. Any other answer is tried again. Ignore a repeated `id`.

## Security

- Compression is not encryption. Anyone who sees the link or QR code can read the token and the address.
- Make one link for each user. Prefer a token you can cancel.
- Do not put a setup QR code on a public page, in a public chat, or in a screenshot.
- The user still reviews the real host in the app. A `preset` name does not hide that host.
- After the user adds the setup, they still need SMS permission, alerts, and battery settings on the phone. Guided setup in the app walks through those steps.

## Check before you ship

- The Python or Node function above produces a link that SMS Router accepts.
- The QR code opens the setup page, then SMS Router, on a real phone.
- The review screen shows the host you meant.
- A second scan adds the setup again. It does not replace the first copy. Tell the user to add it once.
- Limits, field names and defaults are in [setup-link.md](setup-link.md).
