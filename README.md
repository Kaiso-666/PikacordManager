# Pikacord Manager

Non-root installer for [Pikacord](https://github.com/Kaiso-666/Pikacord), a Discord Android client mod.
Users download this app from Releases, tap **Install Pikacord**, and the manager downloads the pinned
official Discord APK, patches it on-device (package rename, Pikacord loader, label/icon — later
milestones), signs it and installs it next to the official Discord app.

The manager never bundles or redistributes Discord's APK; it fetches the pinned version at runtime
and verifies its SHA-256 against `pikacord-manifest.json` from the Pikacord `builds` branch.

## Download

[**Download pikacord-manager.apk**](https://github.com/Kaiso-666/PikacordManager/releases/latest/download/pikacord-manager.apk)
(latest GitHub Release; stable URL).

1. Install the APK; allow "Install unknown apps" for Pikacord Manager when prompted.
2. Tap **Install Pikacord** — it downloads the pinned Discord 358.15 parts + Pikacord bundle
   (~235 MB on arm64), patches/signs them on-device and opens the system installer prompt.
3. Confirm. Pikacord installs as `app.pikacord` next to the untouched official Discord app.

Release APKs are signed with the Pikacord Manager release key (certificate SHA-256
`4d283586f200ee59f797feff9f33a3dac7752b9fedd9a8ae372f9a73ed7bf530`, valid until 2056); the
private key lives only in GitHub Actions secrets (`RELEASE_KEY_PKCS8_B64`, `RELEASE_CERT_PEM_B64`).
Releases are cut by pushing a `v*` tag or running the `Release` workflow
(`.github/workflows/release.yml`: `:app:assembleRelease` → zipalign → apksigner v2+v3 → GitHub Release).

## Status — on-device pipeline (M3, builds in CI; device test pending)

- Runs in `InstallService`, a foreground `dataSync` service with a progress notification and a
  partial wake lock, so the download/patch/sign work keeps going when the app is backgrounded or
  the screen turns off. State lives in `Pipeline` (`StateFlow`); `MainActivity` only renders it.
- UI (Material 3 dark, electric-yellow brand): hero tile + tagline, status card with state dot and
  linear progress, big Install button, size hint, "What happens when you tap Install" card, footer.
- `InstallService` -> `ApkPatcher.prepare()` -> `ApkInstaller.install()`:
  1. Fetch `pikacord-manifest.json` (schema 1) from the Pikacord `builds` branch.
  2. Pick the ABI split from `Build.SUPPORTED_ABIS` (`arm64_v8a`, `armeabi_v7a`, `x86`, `x86_64`).
  3. Download `base`, `config.en`, `config.xxhdpi`, the ABI split and `pikacord.hbc` from the pinned
     tracker path (`<tracker>/<path>/<part>`, no extension) and verify size + SHA-256 of every file.
  4. Load or create the PKCS12 signing identity (`filesDir/signing.p12`, password in private prefs).
  5. `DiscordPatchStep.patchAll(base, splits, outDir, ManifestPatch(), hbcAsset = pikacord.hbc)`:
     manifest rename on all parts, HBC asset + dex loader hook on base, streaming rebuild + 16 KiB
     align, apksig v2+v3 signature.
  6. `PackageInstaller` session (`MODE_FULL_INSTALL`) with base + 3 splits; `InstallResultReceiver`
     reports `NeedConfirm` / `Success` / `Failure` to the service. The confirm intent opens directly
     when the app is in front; otherwise the foreground notification doubles as the confirm prompt
     (tap it to show the system dialog). Success/failure ends in a notification.
- `REQUEST_INSTALL_PACKAGES` is declared; the app sends the user to "Install unknown apps" settings
  if the permission is not granted.
- Only `config.en` and `config.xxhdpi` are installed as config splits for now (English UI; xxhdpi
  resources, scaled on other densities). Other languages/densities are a follow-up.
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
