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

The patched APK can only update an earlier install that was signed with the same key. Set:

| Name | Kind | Value |
|---|---|---|
| `MORPHE_KEYSTORE` | secret | the keystore, base64: `base64 -i my.keystore \| pbcopy` |
| `KEYSTORE_ALIAS` | variable, optional | key alias. Default `alias` (as the revanced-creator keystore) |
| `KEYSTORE_PASSWORD` | secret, optional | key password. Default `ReVanced` (as the revanced-creator keystore) |
| `EXPECTED_CERT_SHA256` | variable, optional | the certificate SHA-256; the build fails if the APK is signed with another key |

Without `MORPHE_KEYSTORE` the build works but signs with a new random key every time (it warns).

## Local use

Needs bash, curl, jq and Java 21+ (a JDK, with javac, for `package_name` and `settings_defaults`).

```bash
./patch.sh                                   # newest supported version
apk_version=13.4.4 ./patch.sh                # a given version
patches_tag=v0.0.28 ./patch.sh               # a given release of the patches
additional_args="-d 'Hide Stories' -e 'Black and white launch logo'" ./patch.sh
apk_filename=Telegram-13.3.1.apk ./patch.sh  # a local stock APK
package_name=org.telegram.messenger ./patch.sh  # install as the Play Store package name
settings_defaults= ./patch.sh                # keep HushTelegram's setting defaults
./patch.sh --list-versions                   # supported versions only
```

All settings are environment variables, documented at the top of [patch.sh](patch.sh):
`apk_version`, `apk_filename`, `apk_repo`, `app_package`, `patches_repo`, `patches_tag`, `cli_tag`,
`force`, `output_apk`, `additional_args`, `package_name`, `settings_defaults`, `GITHUB_TOKEN`,
`MORPHE_DATA_DIR`.

patch.sh stops when:
- the version is not supported by the patches (`force=1` patches it anyway);
- an `-e`/`-d` patch name in `additional_args` is not in the bundle (Morphe would ignore it);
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

- Push notifications use Google's Firebase, which may not accept an app re-signed with another key;
  Repair Firebase push registration is meant to fix that. If notifications still don't arrive, turn on Telegram's **Settings › Notifications › Keep-Alive Service**
  (and **Background Connection**).
