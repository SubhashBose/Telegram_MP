# telegram-morphe

Builds a patched **Telegram** with [Morphe](https://morphe.software) CLI and the
[SysAdminDoc/HushTelegram](https://github.com/SysAdminDoc/HushTelegram) patches bundle, in GitHub Actions or locally.

- App: the telegram.org version of Telegram (`org.telegram.messenger.web`). CI builds install as
  `org.telegram.messenger` by default, see [Package name](#package-name).
- Stock APKs: [SubhashBose/TelegramVersionReleases](https://github.com/SubhashBose/TelegramVersionReleases),
  one release per Telegram version, tagged `v<version>` (e.g. `v13.3.1` → `Telegram-13.3.1.apk`).
  Nothing has to be uploaded by hand.
- Version: by default the newest Telegram version that the patches support and that is released there.
- Output: `morphe-telegram-<version>.apk`; in releases `telegram.apk`, tagged `v<version>`.

## GitHub Actions

| Workflow | What it does |
|---|---|
| **Build** (`build.yml`) | **Daily** (03:17 UTC): if the latest patches release supports a higher Telegram version than this repo's newest `v<version>` release, builds it and publishes release **`v<Telegram version>`** with the APK as **`telegram.apk`**. Otherwise does nothing. **By hand**: builds with the inputs (Telegram version, patches tag such as a `-dev` release, package name with default `org.telegram.messenger`, extra Morphe arguments, force), uploads the APK as the `morphe-telegram` artifact, and publishes it the same way unless **release** is unticked (an existing release of that version gets the new APK). The run summary shows the versions and the signing certificate. |
| **Supported versions** (`versions.yml`) | Lists the Telegram versions the patches support and the version a build would use, in the run summary. |

The daily check only follows stable patches releases (not `-dev` ones), and only Telegram versions
that are released in the stock APK repo. GitHub turns off scheduled workflows after 60 days without
activity in the repo; turn the workflow back on in the Actions tab when that happens.

### Signing

Every build is signed with the same key, so each APK installs as an update over the previous one.

| Name | Kind | Value |
|---|---|---|
| `MORPHE_KEYSTORE` | secret, **required** | the keystore, base64: `base64 -i my.keystore \| pbcopy` |
| `KEYSTORE_ALIAS` | variable, optional | key alias. Default `alias` (as the revanced-creator keystore) |
| `KEYSTORE_PASSWORD` | secret, optional | key password. Default `ReVanced` (as the revanced-creator keystore) |
| `EXPECTED_CERT_SHA256` | variable, optional | the certificate SHA-256 the APK must have. Default `27ee12e4…d86f`, the revanced-creator keystore (CN=ReVanced) |

The build fails without `MORPHE_KEYSTORE`, and it fails before upload and release if the APK's
certificate is not `EXPECTED_CERT_SHA256`, so an APK signed with another key is never published.
To move to another key, set `EXPECTED_CERT_SHA256` to its SHA-256 (it then can't update installs
signed with the old key).

## Local use

Needs bash, curl, jq, unzip and Java 21+ (a JDK, with javac, for `package_name` and `settings_defaults`).

```bash
./patch.sh                                   # newest supported version
apk_version=13.4.4 ./patch.sh                # a given version
patches_tag=v0.0.28 ./patch.sh               # a given release of the patches
additional_args="-d 'Hide Stories' -e 'Black and white launch logo'" ./patch.sh
apk_filename=Telegram-13.3.1.apk ./patch.sh  # a local stock APK
package_name=org.telegram.messenger ./patch.sh  # install as the Play Store package name
signature_spoof=surgical ./patch.sh          # sign-in-only cert spoof (no global hook)
settings_defaults= ./patch.sh                # keep HushTelegram's setting defaults
icon_colors='#34E0A1,#0FA37F' ./patch.sh     # an emerald icon instead of violet
icon_colors= ./patch.sh                      # keep Telegram's own icon
./patch.sh --list-versions                   # supported versions only
```

All settings are environment variables, documented at the top of [patch.sh](patch.sh):
`apk_version`, `apk_filename`, `apk_repo`, `app_package`, `patches_repo`, `patches_tag`, `cli_tag`,
`force`, `output_apk`, `additional_args`, `package_name`, `settings_defaults`, `icon_colors`, `signature_spoof`,
`signature_patches_repo`, `signature_patches_tag`, `signin_cert_sha256`, `maps_api_key`, `GITHUB_TOKEN`,
`MORPHE_DATA_DIR`.

patch.sh stops when:
- the version is not supported by the patches (`force=1` patches it anyway);
- an `-e`/`-d` patch name in `additional_args` is not in the bundle (Morphe would ignore it);
- the stock APK is not signed with Telegram's certificate (see [Signing certificate spoof](#signing-certificate-spoof));
- the APK is another app, or no patch was applied;
- a key in `settings-defaults.txt` is not a HushTelegram setting.

## Patches

[SysAdminDoc/HushTelegram](https://github.com/SysAdminDoc/HushTelegram) v0.0.28 has 81 patches
and supports Telegram 13.4.4. The build uses the bundle's defaults: 77 patches are applied and 4
are not. Its [patches-list.json](https://github.com/SysAdminDoc/HushTelegram/blob/main/patches-list.json)
describes each patch.

Most patches add a switch under Telegram **Settings › HushTelegram**, and most switches start
**off**. These start on (before [Setting defaults](#setting-defaults)):

- Ads and clutter: Hide ads, Hide promotional banners, Hide sponsored proxy channel, Hide Premium,
  gifts and Stars, Hide Stories, Hide recommendations, Hide popular apps, Quiet contacts nag,
  Disable pull to next channel (the channel switch only)
- Privacy: Disable analytics, Disable call debug upload, Open links externally
- Updates: Disable update checks
- Fixes: Repair Firebase push registration, Keep captions with their photos, Never send an
  uncropped photo
- Others: the proxy button on the sign-in screen, Keep-Alive running in front, reaction
  notifications

Not applied unless asked for with `-e` (in **additional_args**):

- **Black and white launch logo**: a white logo on black at launch, with AMOLED black on.
- **HushTelegram icon and name**: HushTelegram's own icon, with options `appName` and `iconStyle`.
- **Use registered Maps API key**: option `apiKey`.
- **Use registered Telegram API credentials**: options `apiId` and `apiHash`.

**Repair Firebase push registration** lets Firebase push notifications accept the re-signed app. When
the app's package is `org.telegram.messenger` or `org.telegram.messenger.web`, Firebase is sent
Telegram's own certificate instead of ours.

### Signing certificate spoof

After Morphe re-signs the app, its signing certificate is no longer Telegram's. Telegram's server
then refuses the built-in API ID and sign-in fails with `API_ID_PUBLISHED_FLOOD`. Two mechanisms
can make Telegram see its original certificate, chosen with `signature_spoof`:

- **`both`** (default) — `global` and `surgical` together. The hook covers every certificate
  check in the app, and the sign-in fingerprint is also written in place, so sign-in works even
  if the hook were installed after `ConnectionsManager` reads the certificate. Both give the same
  fingerprint, so they don't conflict. If a Telegram update breaks the surgical patch's anchor,
  the build stops; use `global` until it is fixed.
- **`global`** — rahul9999xda/morphe-patches' universal **Spoof app signature** hook.
  It installs an `Application` hook that swaps the re-signed certificate back to the original for
  **every** signature check in the app, not only sign-in (based on ApkSignatureKillerEx). The build
  loads that bundle, enables only this one patch, and disables all of its app-specific patches
  (Hush provides those). The hook is pinned to the installed package, after any rename. Does not
  defeat Google Play Integrity / hardware attestation.
- **`surgical`** — the **Spoof sign-in certificate** patch in [custom-patches/](custom-patches/).
  It overwrites only the one fingerprint `ConnectionsManager` sends at sign-in, with the stock
  certificate's SHA-256. Lighter (no extra bundle, no runtime hook), but covers only sign-in; if a
  Telegram update sent the certificate from another place, it wouldn't be caught.
- **`off`** — no spoof. Sign-in then needs your own API ID from my.telegram.org, which you can
  enter on HushTelegram's error screen with no repatching (`spoof_signin_cert=0` also sets this).

Choose it with the `signature_spoof` setting: locally `signature_spoof=surgical ./patch.sh`; in
GitHub Actions, the **Build** workflow's manual run has a `signature_spoof` dropdown (both /
global / surgical / off). The daily scheduled run always uses `both`.

Every build reads the certificate of the stock APK it patches (with `keytool`) and stops if it is
not Telegram's own (CN=Nikolay Kudashov, VK, SHA-256 `49C1522548…4DCC38E1`, the same for the
telegram.org and Play builds), so a stock APK that isn't Telegram's is never patched. It shows the
certificate and the spoof mode in the CI run summary.

- `signature_patches_repo` / `signature_patches_tag` — the bundle the `global` hook comes from
  (default `rahul9999xda/morphe-patches`, latest release).
- `signin_cert_sha256=<hex>` (colons allowed) — the certificate the stock APK
  must have, e.g. if Telegram ever changes its signing key.
- A spoof tells Telegram's server the build is the official app, which is against Telegram's API
  terms; use it at your own risk.

### Setting defaults

[settings-defaults.txt](settings-defaults.txt) changes which HushTelegram switches start on or off,
through the "HushTelegram setting defaults" patch in [custom-patches/](custom-patches/). It
lists one `<key>=<true|false>` per line, using the keys from Hush's `Settings.java` and
`SettingsRoutes.java`. Currently:

- Start off: Hide promotional banners, Hide Stories, and under Ways in: Long press on the chat list
  title, Row in the side menu, Home screen shortcut. Row in Telegram's Settings stays on, so
  Settings › HushTelegram is still there.
- Start on: Ghost mode button, Read receipts button, Record button on calls, Save recordings as
  Opus, Camera only on tap, Remove link tracking tags, Special contacts, Exact numbers, Message
  times with seconds. The Read receipts button only shows while Ghost mode and its No read
  receipts are on.

Hush only stores a switch that differs from its
default, so on an existing install the switches you never changed follow the new defaults, and
the ones you changed keep your choice. The build fails if a key is not a HushTelegram setting,
e.g. after Hush renames one. Set `settings_defaults` to an empty string to keep Hush's defaults
(locally).

## Maps (location sharing)

Telegram's location picker shows Google Maps with Telegram's own Maps key. Google accepts that key
only for Telegram's package signed with Telegram's certificate, so in this re-signed build the map
is **blank**. The signature spoof doesn't help here: Google Play services checks the certificate
outside the app. The fix is a Maps key of your own, which the build puts in with HushTelegram's
**Use registered Maps API key** patch.

1. In the [Google Cloud console](https://console.cloud.google.com/), create a project and enable
   **Maps SDK for Android**. Google requires a billing account on the project; check Google's
   current pricing for the Maps SDK.
2. Under **APIs & Services › Credentials**, create an **API key** and restrict it:
   - Application restriction: **Android apps**, add package `org.telegram.messenger` (the CI
     default package name; add any other package name you build) with SHA-1
     `27:F8:FD:D9:B9:AE:B9:CC:9B:5E:95:BB:33:B5:2C:C2:16:B0:8B:A2` (the CN=ReVanced key the builds are signed with).
   - API restriction: **Maps SDK for Android** only.
3. Add the key as the repository secret **`MAPS_API_KEY`**. Locally: `maps_api_key=AIza... ./patch.sh`.

Without the secret the build still works, with a notice that the map will be blank. A key that
isn't 39 characters (`AIza...`) stops the build. The key ends up inside the APK, as every Android
Maps key does; the package and SHA-1 restriction is what keeps others from using it.

## Launcher icon

So the patched app is easy to tell from the official one on the home screen, the "Custom launcher
icon" patch in [custom-patches/](custom-patches/) gives it Telegram's white paper plane over a
violet gradient (`#9B7BFF` at the top to `#6A3DE8` at the bottom). It is drawn in XML, with no
pictures, so it is sharp at every size:

- Android 8 and up: an adaptive icon, cut to whatever shape the launcher uses;
- Android 13 and up: a themed icon (the plane alone) when themed icons are on;
- older Android: a round badge.

Notifications keep Telegram's blue tint, which Android also uses for the letter avatars of contacts
without a photo. The badge on a notification is the launcher icon on newer Android; if it still shows
the old icon after an update, restart the phone (Android caches it). The patch's `notificationColor`
option changes the tint if wanted.

Other colors: `icon_colors=top,bottom`, e.g. `icon_colors='#34E0A1,#0FA37F'`. `icon_colors=` (empty)
keeps Telegram's icon. An alternate icon picked in Telegram's settings keeps its own look.

## Package name

The stock APK is `org.telegram.messenger.web`. With `package_name` (local) or the **package name**
input (CI, default `org.telegram.messenger`), the "Change package name" patch in
[custom-patches/](custom-patches/) changes the package the app installs as.

It renames everything derived from the package name, as a build with that package name has it
(the Play Store Telegram for `org.telegram.messenger`):

- the manifest's package name;
- every manifest name under it: provider authorities, permissions and so on, e.g.
  `org.telegram.messenger.web.provider` → `org.telegram.messenger.provider`;
- the same names in the code: Telegram has its provider names built in, and so does HushTelegram's
  Copy photo. This runs after all other patches, so code they add is renamed too.

As `org.telegram.messenger` it installs next to the official telegram.org Telegram, but not next to
the Play Store Telegram (same package): uninstall that first. A package name of its own (e.g.
`org.telegram.messenger.morphe`) installs next to both. With such a name, Repair Firebase push
registration does nothing (it only covers Telegram's own package names), so push notifications
may not arrive.
- Switching between package names is a new app on the phone: log in again.

## Notes

- Sign-in refused with `API_ID_PUBLISHED_FLOOD`: the signature spoof prevents this (see
  [Signing certificate spoof](#signing-certificate-spoof)). If it still happens, Telegram has added
  a check a signature spoof can't beat (e.g. Play Integrity); use your own API ID instead
  (`signature_spoof=off`).
- Push notifications use Google's Firebase, which may not accept an app re-signed with another key;
  Repair Firebase push registration is meant to fix that. If notifications still don't arrive, turn on Telegram's **Settings › Notifications › Keep-Alive Service**
  (and **Background Connection**).
