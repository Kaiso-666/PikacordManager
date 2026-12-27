# Pikacord Manager

Non-root installer for [Pikacord](https://github.com/Kaiso-666/Pikacord), a Discord Android client mod.
Users download this app from Releases, tap **Install Pikacord**, and the manager reads the official
Discord APK already installed on the phone (base + all splits), saves a copy of it, asks the user to
uninstall the official app, then patches those files on-device (Pikacord loader + bundle), signs them
with a local key and installs Pikacord in Discord's place — keeping package `com.discord`, because
renaming the package breaks Discord's own startup. Later Pikacord builds install right over it.
If Discord is not installed (and no saved copy exists), it downloads the pinned Discord 358.15 parts
from `pikacord-manifest.json` on the Pikacord `builds` branch and verifies their SHA-256 instead.

The manager never bundles or redistributes Discord's APK; the on-device path keeps everything local.

Support server: [discord.gg/JbJjgkMjEF](https://discord.gg/JbJjgkMjEF) · Site: [kaiso-666.github.io/Pikacord](https://kaiso-666.github.io/Pikacord/)

## Download

[**Download pikacord-manager.apk**](https://github.com/Kaiso-666/PikacordManager/releases/latest/download/pikacord-manager.apk)
(latest GitHub Release; stable URL).

1. Install the APK; allow "Install unknown apps" for Pikacord Manager when prompted.
2. Tap **Install Pikacord** while Discord is installed — it saves Discord's APKs (base + every split,
   exact version your phone runs) and stops with a message to uninstall the official Discord app
   (its local data/login on this phone is removed).
3. Uninstall Discord, tap Install again, confirm: Pikacord installs in Discord's place
   (package `com.discord`, launcher name Discord). No big download unless Discord is missing.

Release APKs are signed with the Pikacord Manager release key (certificate SHA-256
`4d283586f200ee59f797feff9f33a3dac7752b9fedd9a8ae372f9a73ed7bf530`, valid until 2056); the
private key lives only in GitHub Actions secrets (`RELEASE_KEY_PKCS8_B64`, `RELEASE_CERT_PEM_B64`).
Releases are cut by pushing a `v*` tag or running the `Release` workflow
(`.github/workflows/release.yml`: `:app:assembleRelease` → zipalign → apksigner v2+v3 → GitHub Release).

## Status — on-device pipeline (M3, builds in CI; device test pending)

- Runs in `InstallService`, a foreground `dataSync` service with a progress notification and a
  partial wake lock, so the download/patch/sign work keeps going when the app is backgrounded or
  the screen turns off. State lives in `Pipeline` (`StateFlow`); `MainActivity` only renders it.
- UI (Material 3 dark, electric-yellow accent, calm/plain copy — no hype): compact header with icon,
  name and version; status card (title + detail + progress); one primary action (Install → Open
  Pikacord, with a small "Install again" link once installed); "How it works" card; tappable
  source/releases row; version/legal footer.
- Update check: on launch the app asks GitHub Releases for `releases/latest` (silent on failure),
  shows an "Update available · vX.Y.Z" card + header chip when newer, and can download + install the
  new manager APK in-app (`UpdateChecker` + `PackageInstaller`). Version compare is numeric dotted.
- `InstallService` -> `ApkPatcher.prepare()` -> `ApkInstaller.install()`:
  1. Fetch `pikacord-manifest.json` (schema 1) from the Pikacord `builds` branch and the `pikacord.hbc`
     bundle (size + SHA-256 verified).
  2. Prefer the official Discord app installed on the device (`InstalledDiscord.fromPackage`:
     `com.discord` base + `splitSourceDirs`, via `<queries>` package visibility; APKs are world-readable
     in `/data/app`) or a saved copy (`filesDir/discord-source`, snapshotted once per version) and patch
     those files — exact device build, all splits, zero big downloads. `keepPackage` (default true)
     leaves AndroidManifest.xml untouched; if stock Discord is still installed the pipeline saves the
     copy and asks for the uninstall first, while an already-patched `com.discord` (contains
     `assets/pikacord.hbc`) is updated in place.
  3. Fallback only: pick the ABI split from `Build.SUPPORTED_ABIS`, download `base`, `config.en`,
     `config.xxhdpi`, the ABI split from the pinned tracker path and verify size + SHA-256 of every file.
  4. Load or create the PKCS12 signing identity (`filesDir/signing.p12`, password in private prefs).
  5. `DiscordPatchStep.patchAll(base, splits, outDir, ManifestPatch(), hbcAsset = pikacord.hbc)`:
     manifest rename on all parts, HBC asset + dex loader hook on base, streaming rebuild + 16 KiB
     align, apksig v2+v3 signature.
  6. `PackageInstaller` session (`MODE_FULL_INSTALL`) with the patched base + all patched splits;
     `InstallResultReceiver` reports `NeedConfirm` / `Success` / `Failure` to the service. The confirm
     intent opens directly when the app is in front; otherwise the foreground notification doubles as
     the confirm prompt (tap it to show the system dialog). Success/failure ends in a notification.
- `REQUEST_INSTALL_PACKAGES` is declared; the app sends the user to "Install unknown apps" settings
  if the permission is not granted.
- The installed-Discord path keeps every split the phone has (all languages, densities, ABI/features),
  so Pikacord matches stock Discord exactly; the pinned-download fallback still ships base +
  `config.en` + `config.xxhdpi` + the ABI split only.
- Known build note: `SignerConfig.Builder` (apksig) triggers one Java deprecation warning; harmless.

## Status — `:apkio` module (offline CI only, verified in Actions)

- `:apkio` patches real Discord 358.15 base + `config.en` splits: manifest rename (`:axml`) ->
  raw-ZIP rebuild (old JAR signatures + signing block dropped, `.so` aligned to 16 KiB) ->
  apksig v2+v3 signing (v1 off) with a BouncyCastle self-signed PKCS12 identity.
- CI `apkio-test.yml` validates the outputs with `apksigner verify`, `aapt2 dump badging`
  (package `app.pikacord`, label `Pikacord`, split id kept) and `zipalign -c -P 16`.
- On-device wiring (the Android manager calling `:axml` + `:apkio`) comes with milestone 3.

## Status — loader hook (dex patch)

- `LoaderPatch` (dexlib2 `org.smali:dexlib2:2.5.2`) locates the static accessor on
  `Lcom/facebook/react/runtime/ReactInstance;` with descriptor
  `(Lcom/facebook/react/runtime/ReactInstance;Landroid/content/res/AssetManager;Ljava/lang/String;)V`
  (in Discord 358.15 it lives in `classes3.dex` and is named `a`) and verifies that its body
  `invoke-direct`s `loadJSBundleFromAssets`.
- The accessor body is replaced with: `const-string v0, "assets://pikacord.hbc"`,
  `invoke-direct {v1, v2, v0}` `loadJSBundleFromAssets` (our bundle),
  `invoke-direct {v1, v2, v3}` `loadJSBundleFromAssets` (Discord's original asset), `return-void`.
  Our Hermes bytecode therefore runs in Discord's JS runtime right before `index.android.bundle`.
- `DiscordPatchStep.patch(..., hbcAsset = file)` adds `assets/pikacord.hbc` to the base APK and
  applies the dex patch; splits are manifest-renamed only. CI test asserts the asset bytes and
  disassembles the patched method with dexlib2; `dexdump -d` re-checks the dex in the workflow.

## Build

Nothing needs to be installed locally — GitHub Actions builds it (`.github/workflows/build.yml` debug;
`.github/workflows/release.yml` signed release):
JDK 21, Android SDK platform 35 + build-tools 35.0.0, Gradle 8.9, AGP 8.7.3, Kotlin 2.0.21.

## License

BSD-3-Clause, see [LICENSE](LICENSE). Copyright (c) 2026, Kaiso-666.

## Manager tabs

- **Home** — install / reinstall Pikacord, live Pikacord status, Pikacord app icon picker (Discord default, Classic, Neon, Paper; baked into the patched APK on the next install).
- **Plugins** — enable/disable/update/install/remove Vendetta (and repository) plugins, add a plugin by URL.
- **Settings** — every Pikacord setting (developer settings, Discord experiments, safe mode, eval command, debugger URL, custom load URL, React DevTools).
- **Log** — tail of `Android/media/com.discord/pikacord.log`.

Plugins and settings are synced through JSON files in `Android/media/com.discord` (`pikacord-control.json` written by the manager, `pikacord-state.json` written by the Pikacord bundle). Requires "All files access" on Android 11+. Changes apply the next time Pikacord is open (or at its next launch).
