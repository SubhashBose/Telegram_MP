# telegram-morphe

Builds a patched **Telegram** with [Morphe](https://morphe.software) CLI and the
[rahul9999xda/morphe-patches](https://github.com/rahul9999xda/morphe-patches) bundle, in GitHub Actions or locally.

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

Needs bash, curl, jq and Java 21+ (a JDK, with javac, for `package_name`).

```bash
./patch.sh                                   # newest supported version
apk_version=13.3.1 ./patch.sh                # a given version
patches_tag=v1.20.0-dev1 ./patch.sh          # a dev release of the patches
additional_args="-d 'Unlock Premium'" ./patch.sh
apk_filename=Telegram-13.3.1.apk ./patch.sh  # a local stock APK
package_name=org.telegram.messenger ./patch.sh  # install as the Play Store package name
./patch.sh --list-versions                   # supported versions only
```

All settings are environment variables, documented at the top of [patch.sh](patch.sh):
`apk_version`, `apk_filename`, `apk_repo`, `app_package`, `patches_repo`, `patches_tag`, `cli_tag`,
`force`, `output_apk`, `additional_args`, `package_name`, `GITHUB_TOKEN`, `MORPHE_DATA_DIR`.

patch.sh stops when:
- the version is not supported by the patches (`force=1` patches it anyway);
- an `-e`/`-d` patch name in `additional_args` is not in the bundle (Morphe would ignore it);
- the APK is another app, or no patch was applied.

## Patches

rahul9999xda/morphe-patches v1.19.0 supports Telegram 13.3.1. On by default (14):
Anti-delete messages, Anti-disappearing media, Anti-screenshot notification, Bypass channel restrictions,
Bypass content restrictions, Bypass integrity check, Disable auto-update, Download speed boost,
Hide Stories read status, Hide typing indicator, Morphe Settings, Remove ads, Unlock Premium, Voice to music.

Off by default, and off in our builds: Disable channel switching (a no-op for now), Spoof app signature
and Spoof install source (the Firebase fix below already makes the app see its original certificate).

The Build workflow turns on three patches that are off by default in the bundle (`TG_ENABLED` in
[build.yml](.github/workflows/build.yml)):

- **Disable telemetry and analytics** turns off Firebase Analytics and Crashlytics and Telegram's own
  usage logging (not push notifications).

The other two make Firebase push notifications accept the re-signed app:

- **Provide Original app certificate** reads Telegram's signing certificate from the stock APK.
- **Fix Firebase after re-signing** makes the app, and Firebase in it, see that certificate as its own.
  With a changed package name it works for the new name (see [Package name](#package-name)).

Locally: `additional_args="-e 'Fix Firebase after re-signing' -e 'Provide Original app certificate' -e 'Disable telemetry and analytics'" ./patch.sh`.

The patched app has a **Morphe Settings** screen in Telegram's settings.

## Package name

The stock APK is `org.telegram.messenger.web`. With `package_name` (local) or the **package name**
input (CI, default `org.telegram.messenger`), the "Change package name" patch in
[custom-patches/](custom-patches/) changes the package the app installs as.

It renames everything derived from the package name, as a build with that package name has it
(the Play Store Telegram for `org.telegram.messenger`):

- the manifest's package name;
- every manifest name under it: provider authorities, permissions and so on, e.g.
  `org.telegram.messenger.web.provider` → `org.telegram.messenger.provider`;
- the same names in the code: Telegram has its provider names built in, and the signature spoof of
  "Fix Firebase after re-signing" acts only on the package it was given. This runs after all other
  patches, so code they add is renamed too.

As `org.telegram.messenger` it installs next to the official telegram.org Telegram, but not next to
the Play Store Telegram (same package): uninstall that first. A package name of its own (e.g.
`org.telegram.messenger.morphe`) installs next to both.
- Switching between package names is a new app on the phone: log in again.

## Notes

- Push notifications use Google's Firebase, which may not accept an app re-signed with another key;
  the Firebase patches above are meant to fix that. If notifications still don't arrive, turn on Telegram's **Settings › Notifications › Keep-Alive Service**
  (and **Background Connection**).
