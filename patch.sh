#!/usr/bin/env bash
#-------------------------------------------------------------------#
#  telegram-morphe: patch Telegram with Morphe CLI + Morphe patches  #
#-------------------------------------------------------------------#
#  deps: bash, curl, jq, java (21+); javac for package_name         #
#-------------------------------------------------------------------#
#
# Patches the telegram.org version of Telegram (org.telegram.messenger.web). The stock
# APKs come from a GitHub repo that has one release per Telegram version, tagged
# v<version>, with the APK as an asset (SubhashBose/TelegramVersionReleases).
#
# Settings (all optional, pass as environment variables):
#
#   apk_version       Telegram version to patch. Default: the newest version that is both
#                     supported by the patches and released in apk_repo.
#   apk_filename      local stock APK (.apk/.apkm/.xapk/.apks): skips the download and
#                     the version lookup.
#   apk_repo          GitHub repo with the stock APKs, one release per version tagged
#                     v<version>. Default: SubhashBose/TelegramVersionReleases
#   app_package       package of the app to patch. Default: org.telegram.messenger.web
#   patches_repo      GitHub repo with the .mpp patches bundle, or a local .mpp file.
#                     Default: SysAdminDoc/HushTelegram
#   patches_tag       release tag of patches_repo to use (e.g. a dev release).
#                     Default: latest release
#   cli_tag           release tag of MorpheApp/morphe-desktop to use. Default: latest release
#   force             1 = patch even if apk_version is not supported by the patches
#                     (without apk_version: the newest release in apk_repo)
#   output_apk        output file name. Default: morphe-telegram-<version>.apk
#   additional_args   extra Morphe CLI "patch" arguments, e.g. "-d 'Hide Stories'"
#   package_name      package name the patched app installs as, e.g. org.telegram.messenger,
#                     set by the "Change package name" patch in custom-patches/ (needs a JDK
#                     to build it). Default: unchanged (org.telegram.messenger.web)
#   settings_defaults file with the HushTelegram settings that start on or off differently,
#                     applied by the "HushTelegram setting defaults" patch in custom-patches/
#                     (needs a JDK). Default: settings-defaults.txt next to patch.sh;
#                     set it to an empty string to keep Hush's defaults.
#   icon_colors       the home screen icon's gradient, "top,bottom" (#RRGGBB each), drawn behind
#                     Telegram's white plane by the "Custom launcher icon" patch in custom-patches/
#                     (needs a JDK); notifications are tinted with the bottom color instead of
#                     Telegram's blue. Default: #9B7BFF,#6A3DE8 (violet); set it to an empty
#                     string to keep Telegram's own icon.
#   maps_api_key      your own Google Maps key (AIza...) for the location picker. Telegram's own
#                     key only works for Telegram's certificate, so without this the map is blank.
#                     Applies HushTelegram's "Use registered Maps API key". Default: none.
#   signature_spoof   how the re-signed app makes Telegram see its original certificate, so the
#                     server accepts the built-in API ID (no API_ID_PUBLISHED_FLOOD):
#                       both     (default) global and surgical together: the hook for every check,
#                                and the sign-in fingerprint written in place in case the hook
#                                comes too late for it.
#                       global   rahul9999xda's universal "Spoof app signature" hook,
#                                which spoofs the certificate for every check in the app. Its
#                                app-specific patches are disabled (Hush provides those).
#                       surgical custom "Spoof sign-in certificate" patch: only the fingerprint
#                                ConnectionsManager sends at sign-in.
#                       off      no spoof (sign in with your own my.telegram.org API ID).
#                     spoof_signin_cert=0 is a legacy alias for off.
#   signature_patches_repo / signature_patches_tag  the bundle the global hook comes from, or a
#                     local .mpp. Default: rahul9999xda/morphe-patches, latest release.
#   signin_cert_sha256 the certificate SHA-256 the stock APK must be signed with (hex,
#                     colons allowed). Every build reads the stock APK's certificate and stops if
#                     it is not this one. Default: Telegram's own (CN=Nikolay Kudashov, VK).
#   GITHUB_TOKEN      optional, avoids GitHub API rate limits
#   MORPHE_DATA_DIR   Morphe data folder (keystore, temp files). Default: ./morphe-data
#
# List the Telegram versions the patches support instead of patching:
#
#   ./patch.sh --list-versions
#
# With GITHUB_STEP_SUMMARY set (GitHub Actions), it also writes a table to the job summary, and
# with GITHUB_OUTPUT set the step outputs build_version (the version a build would patch) and
# patches_tag.

set -eo pipefail

RED='\033[0;31m'
YELLOW='\033[1;33m'
BLUE='\033[0;34m'
NC='\033[0m'

out() { printf '%b\n' "$*"; }
die() { out "${RED}$*${NC}" >&2; exit 1; }

need() { command -v "$1" >/dev/null || die "$1 is required, exiting!"; }

gh_api() {
    curl -fsSL --retry 3 \
        -H 'Accept: application/vnd.github+json' \
        ${GITHUB_TOKEN:+-H "Authorization: Bearer $GITHUB_TOKEN"} \
        "https://api.github.com/$1"
}

download() { # <url> <file>
    out "${BLUE}downloading $2${NC}"
    local progress=-sS
    [ -t 2 ] && progress=--progress-bar
    curl -fL --retry 3 "$progress" -o "$2.part" "$1" && mv "$2.part" "$2"
}

# release_asset <repo> <tag|""> <jq regex>  ->  prints "<tag> <asset name> <download url>"
release_asset() {
    local path="releases/latest"
    [ -n "$2" ] && path="releases/tags/$2"
    gh_api "repos/$1/$path" | jq -r --arg re "$3" \
        '. as $r | [.assets[] | select(.name | test($re))][0] | select(. != null) | "\($r.tag_name) \(.name) \(.browser_download_url)"'
}

morphe() { java -jar "$cli_file" "$@"; }

# Telegram's signing certificate (telegram.org and Google Play builds)
TELEGRAM_CERT_SHA256=49C1522548EBACD46CE322B6FD47F6092BB745D0F88082145CAF35E14DCC38E1

hex_upper() { tr -d ': \t' | tr 'a-f' 'A-F'; }

# The SHA-256 of the certificate a stock APK is signed with, uppercase hex without colons.
# For a bundle (.apkm/.xapk/.apks), the certificate of its base APK.
stock_cert_sha256() { # <apk file>
    local apk=$1 tmp sha
    tmp=$(mktemp -d)
    case "$apk" in
        *.apkm|*.xapk|*.apks)
            unzip -p "$apk" base.apk > "$tmp/base.apk" 2>/dev/null && [ -s "$tmp/base.apk" ] ||
                unzip -p "$apk" "$app_package.apk" > "$tmp/base.apk" 2>/dev/null
            apk="$tmp/base.apk" ;;
    esac
    # keytool (in every JDK) reads a v1 (JAR) signature, which Telegram's APKs have
    sha=$(keytool -printcert -jarfile "$apk" 2>/dev/null | sed -n 's/^[[:space:]]*SHA256: //p' | head -n1)
    # apksigner, where there is one, also reads v2/v3-only signatures
    if [ -z "$sha" ] && command -v apksigner >/dev/null; then
        sha=$(apksigner verify --print-certs "$apk" 2>/dev/null |
            sed -n 's/^.*[Ss]igner[^:]*:\{0,1\} certificate SHA-256 digest: //p' | head -n1)
    fi
    rm -rf "$tmp"
    printf '%s' "$sha" | hex_upper
}

setup() {
    : "${apk_repo:=SubhashBose/TelegramVersionReleases}"
    : "${app_package:=org.telegram.messenger.web}"
    : "${patches_repo:=SysAdminDoc/HushTelegram}"
    : "${signature_spoof:=both}"
    : "${signature_patches_repo:=rahul9999xda/morphe-patches}"
    : "${force:=0}"
    : "${MORPHE_DATA_DIR:=$PWD/morphe-data}"
    export MORPHE_DATA_DIR

    need curl
    need jq
    need java
    need keytool
    need unzip
    java_major=$(java -version 2>&1 | awk -F'"' '/version/ {split($2, v, "."); print (v[1] == 1 ? v[2] : v[1]); exit}')
    [ "${java_major:-0}" -ge 21 ] || die "java 21 or newer is required, found ${java_major:-none}, exiting!"
    out "${YELLOW}java version $java_major found${NC}"

    ## Morphe CLI
    read -r cli_tag cli_name cli_url < <(release_asset MorpheApp/morphe-desktop "$cli_tag" '-all\.jar$') ||
        die "getting Morphe CLI release info failed, exiting!"
    [ -n "$cli_url" ] || die "no Morphe CLI jar found in MorpheApp/morphe-desktop ${cli_tag:-latest}, exiting!"
    cli_file=$cli_name
    [ -f "$cli_file" ] || download "$cli_url" "$cli_file"
    out "${YELLOW}morphe cli     : $cli_tag ($cli_file)${NC}"

    ## patches bundle
    if [ -f "$patches_repo" ]; then
        patches_file=$patches_repo
        patches_tag=local
    else
        local name url
        read -r patches_tag name url < <(release_asset "$patches_repo" "$patches_tag" '\.mpp$') ||
            die "getting patches release info from $patches_repo failed, exiting!"
        [ -n "$url" ] || die "no .mpp file found in $patches_repo ${patches_tag:-latest}, exiting!"
        patches_file="${patches_repo//\//_}-${patches_tag}.mpp"
        [ -f "$patches_file" ] || download "$url" "$patches_file"
    fi
    out "${YELLOW}patches        : $patches_repo $patches_tag ($patches_file)${NC}"

    ## signature-spoof bundle (rahul9999xda/morphe-patches): only its universal "Spoof app
    ## signature" hook is used, so Telegram sees its original certificate for every check, not
    ## just at sign-in. Its own (app-specific) patches are disabled; Hush provides those.
    if [ "$signature_spoof" = global ] || [ "$signature_spoof" = both ]; then
        if [ -f "$signature_patches_repo" ]; then
            sig_file=$signature_patches_repo
            sig_tag=local
        else
            local sname surl
            read -r sig_tag sname surl < <(release_asset "$signature_patches_repo" "$signature_patches_tag" '\.mpp$') ||
                die "getting signature patches release info from $signature_patches_repo failed, exiting!"
            [ -n "$surl" ] || die "no .mpp file found in $signature_patches_repo ${signature_patches_tag:-latest}, exiting!"
            sig_file="${signature_patches_repo//\//_}-${sig_tag}.mpp"
            [ -f "$sig_file" ] || download "$surl" "$sig_file"
        fi
        out "${YELLOW}signature spoof: $signature_patches_repo $sig_tag ($sig_file)${NC}"
    fi
}

# The app-specific patches (default-on) of the signature bundle, which must be disabled so only
# its universal "Spoof app signature" is used. Prints one name per line.
signature_app_patches() { # <repo> <tag>
    local list
    if [ -f "$1" ]; then
        list=$(unzip -p "$1" patches-list.json 2>/dev/null)
    else
        list=$(curl -fsSL "https://raw.githubusercontent.com/$1/$2/patches-list.json" 2>/dev/null)
    fi
    [ -n "$list" ] || return 1
    # "default" (rahul) or "use" (some bundles) marks on-by-default; compatiblePackages marks app-specific
    printf '%s' "$list" | jq -r '.patches[] | select(((.default // .use) == true) and (.compatiblePackages != null)) | .name'
}

# supported_versions: "<version> <number of patches>" lines for $app_package, best first:
# most patches, then newest. Morphe prints "\t<version> [versionCodes: ...] (<n> patches)",
# the versionCodes part only for some bundles.
supported_versions() {
    morphe list-versions --patches "$patches_file" -f "$app_package" 2>&1 |
        awk '/^\t[0-9]/ { n = $0; sub(/.*\(/, "", n); sub(/ patch.*/, "", n); print $1, n }' |
        sort -k2,2nr -k1,1Vr
}

# stock_apk <version|"">: "<version> <name> <url>" of the stock APK in $apk_repo
# (release v<version>, or the latest release); fails if there is none
stock_apk() {
    local tag name url
    read -r tag name url < <(release_asset "$apk_repo" "${1:+v$1}" '\.(apk|apkm|xapk|apks)$' 2>/dev/null) &&
        [ -n "$url" ] && echo "${tag#v} $name $url"
}

# Morphe silently ignores unknown patch names in -e/-d, so check them here:
# a renamed patch would otherwise quietly stay enabled (or disabled).
check_patch_names() {
    local names arg next="" bad=()
    names=$(morphe list-patches --patches "$patches_file" -f "$app_package" 2>&1 | sed -n 's/^Name: //p')
    for arg in "${extra_args[@]}"; do
        if [ -n "$next" ]; then
            next=""
            grep -qxF -- "$arg" <<<"$names" || bad+=("$arg")
            continue
        fi
        case "$arg" in
            -e | -d | --enable | --disable) next=1 ;;
            --enable=* | --disable=*) grep -qxF -- "${arg#*=}" <<<"$names" || bad+=("${arg#*=}") ;;
        esac
    done
    if [ "${#bad[@]}" -gt 0 ]; then
        out "${RED}these patches are not in $patches_repo $patches_tag:${NC}"
        printf '  %s\n' "${bad[@]}" >&2
        die "fix the -e/-d names in additional_args (see: java -jar $cli_file list-patches --patches $patches_file -f $app_package), exiting!"
    fi
}

list_versions() {
    local v n list="" use="" line
    setup
    out "${YELLOW}$app_package, $patches_repo $patches_tag:${NC}"
    while read -r v n; do
        [ -n "$v" ] || continue
        list+="${list:+, }$v ($n)"
        if stock_apk "$v" >/dev/null; then
            out "    $v  ($n patches)  released in $apk_repo"
            [ -n "$use" ] || use=$v
        else
            out "    $v  ($n patches)"
        fi
    done < <(supported_versions)
    [ -n "$list" ] || { list="none"; out "    no supported versions"; }
    if [ -n "$use" ]; then
        line=$use
    elif [ "$list" = none ]; then
        line="-"
    else
        line="none: no release v${list%% *} in $apk_repo"
    fi
    out "    build uses: $line"
    latest=$(stock_apk "" | cut -d' ' -f1) || latest="?"
    out "    newest Telegram in $apk_repo: $latest"
    if [ -n "$GITHUB_OUTPUT" ]; then
        # the version a build would patch (empty if none), for the daily check in build.yml
        { echo "build_version=$use"; echo "patches_tag=$patches_tag"; } >> "$GITHUB_OUTPUT"
    fi
    if [ -n "$GITHUB_STEP_SUMMARY" ]; then
        {
            echo "## Supported Telegram versions"
            echo
            echo "Morphe CLI $cli_tag, stock APKs from \`$apk_repo\` (newest: $latest)."
            echo
            echo "| Package | Patches | Supported versions (best first, number of patches) | Version a build uses |"
            echo "|---|---|---|---|"
            echo "| $app_package | $patches_repo $patches_tag | $list | $line |"
        } >> "$GITHUB_STEP_SUMMARY"
    fi
}

main() {
    if [ "$1" = --list-versions ]; then
        list_versions
        return
    fi
    [ $# -eq 0 ] || die "unknown argument '$1' (settings are environment variables, see the top of patch.sh), exiting!"

    setup

    ## stock apk
    if [ -n "$apk_filename" ]; then
        [ -f "$apk_filename" ] || die "$apk_filename does not exist, exiting!"
        [ -n "$apk_version" ] || apk_version=$(basename "$apk_filename" | grep -oE '[0-9]+(\.[0-9]+)+' | head -1)
        [ -n "$apk_version" ] || apk_version=custom
        out "${YELLOW}local apk      : $apk_filename${NC}"
    else
        # versions the patches support, best first
        supported=()
        while read -r v _; do supported+=("$v"); done < <(supported_versions)
        [ "${#supported[@]}" -gt 0 ] || die "$patches_repo $patches_tag supports no version of $app_package, exiting!"
        out "${YELLOW}supported      : ${supported[*]}${NC}"

        if [ -z "$apk_version" ]; then
            for v in "${supported[@]}"; do
                if stock=$(stock_apk "$v"); then apk_version=$v; break; fi
            done
            if [ -z "$apk_version" ]; then
                out "${RED}none of the supported versions (${supported[*]}) is released in https://github.com/$apk_repo/releases${NC}"
                [ "$force" = 1 ] || die "run with force=1 to patch the newest release there anyway, exiting!"
                stock=$(stock_apk "") || die "no release with an apk in $apk_repo, exiting!"
                apk_version=${stock%% *}
            fi
        else
            stock=$(stock_apk "$apk_version") ||
                die "no release v$apk_version with an apk in https://github.com/$apk_repo/releases, exiting!"
        fi

        if ! printf '%s\n' "${supported[@]}" | grep -qxF "$apk_version"; then
            [ "$force" = 1 ] || die "Telegram $apk_version is not supported by $patches_repo $patches_tag (supported: ${supported[*]}); set force=1 to patch anyway, exiting!"
            out "${RED}Telegram $apk_version is not supported by the patches, patching anyway (force=1)${NC}"
            force_args=(--force)
        fi

        read -r _ apk_filename apk_url <<<"$stock"
        [ -f "$apk_filename" ] || download "$apk_url" "$apk_filename"
    fi
    out "${YELLOW}Telegram version to be patched : $apk_version${NC}"

    : "${output_apk:=morphe-telegram-${apk_version}.apk}"

    # additional_args is a shell-quoted string, e.g. "-d 'Hide Stories' -e 'Some patch'"
    eval "extra_args=($additional_args)"
    check_patch_names

    # Google Maps only accepts Telegram's key for Telegram's own certificate; a re-signed app needs
    # a key of its own, restricted to the installed package and this build's signing SHA-1.
    if [ -n "$maps_api_key" ]; then
        [[ "$maps_api_key" =~ ^AIza[0-9A-Za-z_-]{35}$ ]] || die "maps_api_key is not a 39-character Google API key (AIza...), exiting!"
        out "${YELLOW}maps api key   : your own (AIza...${maps_api_key: -4})${NC}"
        extra_args+=(-e "Use registered Maps API key" "-OapiKey=$maps_api_key")
    fi

    ## custom patches bundle (custom-patches/): "Change package name", "HushTelegram setting
    ## defaults", "Custom launcher icon" and the surgical "Spoof sign-in certificate"
    script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
    custom_args=()
    sig_args=()
    install_package=${package_name:-$app_package}

    # The stock APK must be signed with Telegram's key: checked on every build.
    expected_cert=$(printf '%s' "${signin_cert_sha256:-$TELEGRAM_CERT_SHA256}" | hex_upper)
    stock_cert=$(stock_cert_sha256 "$apk_filename")
    [ -n "$stock_cert" ] || die "could not read the signing certificate of $apk_filename, exiting!"
    out "${YELLOW}stock cert     : $stock_cert${NC}"
    [ "$stock_cert" = "$expected_cert" ] ||
        die "$apk_filename is signed with $stock_cert, not Telegram's $expected_cert (set signin_cert_sha256 if that is expected), exiting!"

    # A re-signed app is refused the built-in API ID (API_ID_PUBLISHED_FLOOD). Make Telegram see
    # its original certificate so the server accepts it. Legacy: spoof_signin_cert=0 -> off.
    [ "${spoof_signin_cert:-1}" = 0 ] && signature_spoof=off
    case "$signature_spoof" in
        both|global|surgical|off) ;;
        *) die "signature_spoof must be both, global, surgical or off (got '$signature_spoof'), exiting!" ;;
    esac
    case "$signature_spoof" in
        both|global)
            # rahul's universal "Spoof app signature": swaps the re-signed certificate back to the
            # original for EVERY in-app check, not just sign-in. Its app-specific patches are off.
            local_disable=()
            while IFS= read -r n; do [ -n "$n" ] && local_disable+=(-d "$n"); done \
                < <(signature_app_patches "$signature_patches_repo" "$sig_tag") ||
                die "could not read $signature_patches_repo's patch list to disable its app patches, exiting!"
            [ "${#local_disable[@]}" -gt 0 ] ||
                die "no app-specific patches found to disable in $signature_patches_repo (list format changed?), exiting!"
            # -OpackageName pins the spoof to the installed package (after any rename)
            sig_args=(--patches "$sig_file" -e "Spoof app signature" "-OpackageName=$install_package" "${local_disable[@]}")
            ;;
    esac
    case "$signature_spoof" in
        both|surgical)
            # the sign-in fingerprint itself, written in place: works even if the global hook were
            # installed after ConnectionsManager reads the certificate
            custom_args+=(-e "Spoof sign-in certificate" "-OcertificateSha256=$stock_cert")
            ;;
    esac

    if [ -n "$package_name" ]; then
        out "${YELLOW}package name   : $package_name${NC}"
        custom_args+=(-e "Change package name" "-OpackageName=$package_name")
    fi
    settings_defaults=${settings_defaults-$script_dir/settings-defaults.txt}
    if [ -n "$settings_defaults" ]; then
        [ -f "$settings_defaults" ] || die "settings_defaults file $settings_defaults not found, exiting!"
        # key=true|false lines, without comments and blanks, joined with commas
        defaults=$(sed -e 's/#.*//' -e 's/[[:space:]]//g' -e '/^$/d' "$settings_defaults" | paste -sd, -)
        if [ -n "$defaults" ]; then
            out "${YELLOW}setting defaults: $settings_defaults${NC}"
            custom_args+=(-e "HushTelegram setting defaults" "-Odefaults=$defaults")
        fi
    fi
    icon_colors=${icon_colors-#9B7BFF,#6A3DE8}
    if [ -n "$icon_colors" ]; then
        [[ "$icon_colors" =~ ^(#[0-9A-Fa-f]{6}),(#[0-9A-Fa-f]{6})$ ]] ||
            die "icon_colors must be two colors, top and bottom: #RRGGBB,#RRGGBB (got '$icon_colors'), exiting!"
        out "${YELLOW}launcher icon  : ${BASH_REMATCH[1]} -> ${BASH_REMATCH[2]}${NC}"
        custom_args+=(-e "Custom launcher icon" "-OtopColor=${BASH_REMATCH[1]}" "-ObottomColor=${BASH_REMATCH[2]}")
    fi
    if [ "${#custom_args[@]}" -gt 0 ]; then
        [ -x "$script_dir/custom-patches/build.sh" ] ||
            die "custom-patches/build.sh not found next to patch.sh, exiting!"
        "$script_dir/custom-patches/build.sh" "$cli_file" custom-patches.mpp >/dev/null ||
            die "building custom-patches failed, exiting!"
        custom_args=(--patches custom-patches.mpp "${custom_args[@]}")
    fi

    out "${BLUE}patching started, it may take a while please be patient${NC}"
    patch_log=$(mktemp)
    # -e/-d/-O apply to the bundle given before them, so they go after its --patches
    morphe patch \
        --patches "$patches_file" \
        "${force_args[@]}" \
        "${extra_args[@]}" \
        "${custom_args[@]}" \
        "${sig_args[@]}" \
        --out "$output_apk" \
        "$apk_filename" 2>&1 | tee "$patch_log"

    [ -f "$output_apk" ] || die "patching failed, $output_apk was not created!"
    # Morphe patches any apk, even a wrong one (with no patches), so check what it patched
    apk_package=$(sed -n 's/.*Filtering patches for \([^ ]*\) v.*/\1/p' "$patch_log" | head -1)
    applied=$(sed -n 's/.*Applying \([0-9]*\) patches.*/\1/p' "$patch_log" | head -1)
    rm -f "$patch_log"
    if [ -n "$apk_package" ] && [ "$apk_package" != "$app_package" ]; then
        rm -f "$output_apk"
        die "$apk_filename is $apk_package, not $app_package, exiting!"
    fi
    if [ "$applied" = 0 ]; then
        rm -f "$output_apk"
        die "no patch was applied to $apk_filename, exiting!"
    fi
    out "${BLUE}done: $output_apk${NC}"
    if [ -n "$GITHUB_OUTPUT" ]; then
        { echo "apk_version=$apk_version"; echo "output_apk=$output_apk"
          echo "patches_tag=$patches_tag"; echo "cli_tag=$cli_tag"
          echo "package=${package_name:-$app_package}"; echo "stock_cert_sha256=$stock_cert"
          echo "signature_spoof=$signature_spoof"; } >> "$GITHUB_OUTPUT"
    fi
}

main "$@"

# vim: set sw=4 sts=4 ft=sh:
