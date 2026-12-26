# Releasing SMS Router

Only the owner does this. A tag starts Actions. A reviewer allows signing. The owner decides separately whether to publish a draft. These commands use Linux, Bash, JDK 21, Git and a local checkout. Never put passwords in commands, issues, files in the checkout or screenshots.

## Once, before the first tag

1. On a trusted computer, open a fresh Bash terminal outside the checkout. Save a long random ASCII password in a password manager. Type it only into hidden prompts. Keep the same password for the key and its container. Use the fixed alias `router`. The certificate name will be public.

   Copy each block as a whole, with its outer brackets. They keep later lines out of the password prompt and keep the terminal open if a step fails.

   ```bash
   (
   set -euo pipefail
   umask 077
   mkdir -m 700 "$HOME/sms-router-signing"
   cd "$HOME/sms-router-signing"
   keytool -genkeypair -storetype PKCS12 -keystore router.p12 \
     -alias router -keyalg RSA -keysize 4096 -validity 36500 -dname "CN=SMS Router"
   keytool -exportcert -alias router -keystore router.p12 | sha256sum | cut -d' ' -f1 > certificate.sha256
   echo "Key created"
   )
   ```

2. Mount two separate encrypted drives. Substitute their actual mount points. Store them in separate safe places outside GitHub. Keep recovery access to the password separately. Test each backup before disconnecting it. Enter the password when asked. Continue only after you see `Backup on ... works` for both. The certificate request tests that the private key works and is discarded.

   ```bash
   (
   set -euo pipefail
   umask 077
   cd "$HOME/sms-router-signing"
   for drive in /media/backup1 /media/backup2; do
     mountpoint -q "$drive" || { echo "$drive is not a mounted drive"; exit 1; }
     cp -i router.p12 "$drive/router.p12"
     sync
     cmp router.p12 "$drive/router.p12"
     keytool -certreq -alias router -keystore "$drive/router.p12" >/dev/null
     keytool -exportcert -alias router -keystore "$drive/router.p12" |
       sha256sum | cut -d' ' -f1 | cmp certificate.sha256 -
     echo "Backup on $drive works"
   done
   )
   ```

   Losing all copies or the password means you cannot update existing installs with this key. Uninstalling erases local data including unsent messages. Anyone with the key and password can sign a malicious update. If compromise is suspected, stop releases, remove signing secrets, secure accounts, warn users and plan a trusted migration. Changing the password cannot revoke a stolen copy.

3. In the reviewed release checkout, copy **only the public fingerprint**. Review and commit it before tagging. Compare the file against the original before every signing approval.

   ```bash
   cp "$HOME/sms-router-signing/certificate.sha256" release-certificate.sha256
   git add release-certificate.sha256
   git diff --cached -- release-certificate.sha256
   git commit -m 'Pin the public Android signing certificate'
   ```

4. On github.com open the repository, Settings, Environments, New environment. Name it `release`. Select Required reviewers and add a trusted reviewer. With a separate reviewer, prevent self-review. If you are the sole reviewer you must allow your own approval. Disable administrator bypass. Under Deployment branches and tags select restricted patterns and add **Tags** matching `v*` only. Save. Restrict who can create or change those tags with a repository tag ruleset. Protect the reviewed release branch too.

5. In that environment only, use Add environment secret twice. Set `STORE_PASSWORD` from the password manager. For `KEYSTORE_BASE64`, disable clipboard history and sync on a trusted Linux desktop. With Wayland and wl-clipboard, copy directly to the clipboard. Paste only into GitHub's secret value field, save and clear immediately. Base64 provides no protection. Never display the value or use a web converter.

   ```bash
   base64 -w0 "$HOME/sms-router-signing/router.p12" | wl-copy
   ```

   After saving the secret:

   ```bash
   wl-copy --clear
   ```

## Test release, then final release

1. Review the changes, including every workflow and signing command. Merge only the approved version into `main`. Check Actions is green and the fingerprint matches. The test version in `app/build.gradle.kts` is `versionName = "0.9.0"`, `versionCode = 1`. Never reuse a code from a distributed build, including a draft. Leave the application ID unchanged.

2. Only when ready to start signing, tag the exact reviewed commit. Run one release at a time. Stop if the commit, version or fingerprint differs.

   ```bash
   (
   set -euo pipefail
   git fetch origin main
   git log -1 --oneline origin/main
   git show origin/main:app/build.gradle.kts | grep -E 'version(Name|Code)'
   git show origin/main:release-certificate.sha256 | cmp "$HOME/sms-router-signing/certificate.sha256" -
   echo "Fingerprint matches"
   )
   ```

   Continue only after `Fingerprint matches`.

   ```bash
   tag=v0.9.0
   git tag -a "$tag" origin/main -m "SMS Router $tag"
   git push origin "refs/tags/$tag"
   ```

3. Open Actions, Release. Wait for CI, all five emulator versions, the upgrade test and the clean build. Review the tag, commit, signing script, workflow and public fingerprint again before choosing Review deployments, release, Approve and deploy. A malicious tag could steal the key. Only the signing job uses environment secrets. It checks the last published APK (including a published pre-release), signs and verifies. The next job makes a draft. Signed Actions artifacts may be accessible even while a release is in draft.

4. In Releases, open the draft. Download both files to an empty folder. Run this there. Stop on any error.

   ```bash
   sha256sum --check sms-router.apk.sha256
   ```

   Expect `sms-router.apk: OK`. Review notes, mark 0.9.0 as a **pre-release**, and keep it in draft unless publication is separately approved. Use this same signed APK for the [phone test](phones.md). A draft or pre-release will not appear in the app's latest stable release check.

5. After both phones pass and the owner approves the final review, change the name to `1.0.0`, raise the code to at least `2`, update the changelog and repeat steps 1-4 with `tag=v1.0.0`. Install over 0.9.0 without uninstalling. Check rules, destinations and delivery. Clear pre-release, mark as latest and click Publish release only with final approval. Check the public files and checksum and try Settings on a phone still running 0.9.0.

## Stop or recover

1. Before signing, reject the deployment or cancel the run. If a draft exists, delete the unwanted draft from Releases. Keep a record of every signed build. Do not move or reuse tags.
2. After publication, warn users immediately and withdraw a bad download. Deleting a release cannot recall downloaded copies. Restore the last good source with the same signing key, a new higher name and a code above every distributed build, then repeat the release checks. Avoid uninstalling or clearing data. Export saves configuration only, never waiting messages.
