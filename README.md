# Pikacord Manager

Non-root installer for [Pikacord](https://github.com/Kaiso-666/Pikacord), a Discord Android client mod.
Users download this app from Releases, tap **Install Pikacord**, and the manager downloads the pinned
official Discord APK, patches it on-device (package rename, Pikacord loader, label/icon — later
milestones), signs it and installs it next to the official Discord app.

The manager never bundles or redistributes Discord's APK; it fetches the pinned version at runtime
and verifies its SHA-256 against `pikacord-manifest.json` from the Pikacord `builds` branch.

## Status — milestone 1 (scaffold)

- Manifest fetch, Discord APK download with progress + SHA-256 check, FileProvider installer handoff: wired.
- Patching engine (`ApkPatcher`): `StubPatcher` placeholder — throws "not implemented yet (milestone 2)".
- CI builds a debug APK on every push to `main`.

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

Nothing needs to be installed locally — GitHub Actions builds it (`.github/workflows/build.yml`):
JDK 21, Android SDK platform 35 + build-tools 35.0.0, Gradle 8.9, AGP 8.7.3, Kotlin 2.0.21.

## License

BSD-3-Clause, see [LICENSE](LICENSE). Copyright (c) 2026, Kaiso-666.
