# Mobile runtime

Use for local SHAFT mobile env setup/repair (JDK split, Appium pin, SDK/AVD, emulator memory, doctor loop), APK ABI selection, iOS IPA acceptance, or BrowserStack App Automate config. Cold-boot, memory pressure, and one-Appium rule: [mobile session policy](../mobile-session-policy.md).

## Local environment & pins
- **JDK split (FR-1):** Maven/SHAFT tests (`--release 25`) need Temurin **25** as `JAVA_HOME`; Android Gradle builds often need Temurin **21** with full `javac`. `class file version 69` means wrong JDK.
- **Appium pin (FR-2):** Match SHAFT `MOBILE_ANDROID` catalog (e.g., Appium **3.8.0**, uiautomator2 **8.5.2**) under `~/.local/share/shafthq/*/tools/appium/<version>`.
- **Android SDK / AVD (FR-3):** Set `ANDROID_HOME`=`ANDROID_SDK_ROOT`; put `platform-tools`, `emulator`, and `cmdline-tools/latest/bin` on `PATH`. Prefer `shaft-cli setup doctor|plan|install --profile MOBILE_ANDROID`. Cap auto-selected AVD images at `API <= 36` (`MAX_APPIUM_COMPAT_API = 36`); prefer 4 KB `google_apis` images over `google_apis_ps16k`. Heal dotted minor-API `target=android-0` in `<AVD>.ini` from `<AVD>.avd/config.ini` `image.sysdir.1` and wait on `sys.boot_completed=1`, `pm path android`, and `device_provisioned=1`.
- **Emulator sizing (FR-4):** Follow [mobile session policy](../mobile-session-policy.md) (`MemoryMax=8G` compact headless `<= 1080x2340`; `MemoryMax=10G` headed/high-DPI/`hw.ramSize>=3072`, `disk.dataPartition.size=6144M`, `hw.keyboard=yes`).
- **Session repair loop (FR-5):** (1) `shaft-cli setup doctor --profile MOBILE_ANDROID` + `shaft-cli mobile devices` / `emulator-list` (or `xcrun simctl` on macOS); (2) fix only reported gaps; (3) re-run doctor; (4) run one smoke method (retry 0) or `shaft-cli mobile inspector-start --platform android|ios`; (5) check cloud slots via `shaft-cli setup cloud-status --provider browserstack|lambdatest` and upload via `setup cloud-upload --app <path>`; (6) stop the Appium this agent started.

## Android APK selection
| Target | Prefer | Fallback |
| --- | --- | --- |
| Local x86_64 emulator | universal or x86_64 split | never arm64-only |
| Real arm64 / BrowserStack | arm64-v8a split | universal on ABI error |

```bash
python3 scripts/mobile/android_apk_select.py --abi x86_64 --apk app-universal.apk --kind universal --apk app-arm64.apk --kind arm64-v8a
```
- Force reinstall (`adb install -r -d`) when binary changed under same `versionCode`.
- Refuse release flavors that strip accessibility ids/content-descriptions; require debug/automation flavors against non-prod hosts.

## iOS IPA acceptance & Simulator
1. Real device only for App Automate (`DTPlatformName == iphoneos`, reject `iphonesimulator`).
2. Signing: Development / Ad Hoc / Enterprise (no App Store / TestFlight-only).
3. Architecture: arm64; match backend scheme/debug flags.
4. Probe: `python3 scripts/mobile/ios_ipa_acceptance.py --ipa path/to/app.ipa` (or `--plist path/to/Info.plist`).
5. Local macOS Simulator builds: `xcodebuild -sdk iphonesimulator ONLY_ACTIVE_ARCH=YES CODE_SIGN_IDENTITY=- CODE_SIGNING_REQUIRED=NO CODE_SIGNING_ALLOWED=YES AD_HOC_CODE_SIGNING_ALLOWED=YES CODE_SIGN_STYLE=Manual DEVELOPMENT_TEAM= PROVISIONING_PROFILE_SPECIFIER=`. Do NOT hardcode `ARCHS=arm64 EXCLUDED_ARCHS=x86_64` (breaks Intel Macs). Cold-start defaults: `wdaLaunchTimeout=120000`, `wdaStartupRetries=4`, `wdaStartupRetryInterval=15000`, `simulatorStartupTimeout=180000`.
6. Keep bounded `mobile: dragFromToForDuration` fallbacks on tall SwiftUI/UIKit forms (#8337); see [mobile retest hygiene](mobile-retest-hygiene.md).

## Optional `xtool` Physical iOS Bridge (Linux / WSL2 / macOS) (#8819)
- Strictly optional MIT-licensed CLI (`+0` Maven deps; never bundled); complements `xcrun simctl` and `adb`.
- **Discover devices:** `shaft-cli mobile emulator-list` (`mobile_emulator_list`) runs `xtool devices --no-wait` (always `--no-wait` so it never blocks) and surfaces `connectedIosDevices` across Linux, WSL2, and macOS.
- **Check readiness:** `shaft-cli mobile toolchain --platform iOS` (`mobile_toolchain_status`) reports `xtoolAvailable`, `xtoolVersion`, redacted boolean `xtoolAuthenticated` (`"Logged in."` prefix only — zero Apple ID / Team ID / key leakage), plus Linux `usbmuxd`/`zip`/`unzip` availability.
- **Install / Uninstall:** `shaft-cli mobile install --platform iOS --app path/to/app.ipa target=<udid>` routes `.ipa` (and non-macOS iOS targets) to `xtool install [--udid <udid>] <path.ipa>` after a pure-JDK fail-closed `Payload/*.app/Info.plist` check rejecting simulator builds (`DTPlatformName != iphoneos` or `iPhoneSimulator`-only). `uninstall` routes non-macOS iOS targets to `xtool uninstall`, while macOS Simulator `.app` install/uninstall keeps `xcrun simctl`.
- **Linux / WSL2 prerequisites:** Install `usbmuxd`, `zip`, and `unzip`; on Windows WSL2 forward USB via `usbipd-win` or expose `USBMUXD_SOCKET_ADDRESS`, then run `xtool auth login` locally.

## BrowserStack App Automate
- **Keys only in docs/examples:** `browserStack.userName`, `browserStack.accessKey`, `browserStack.appUrl`, optional `browserStack.local`. Secret-scan every commit; keep keys out of Allure HTML and `browserstack.yml`.
- **Device & app pins:** Validate exact `deviceName`+`platformVersion` against `/app-automate/devices.json` (never invent from memory). Prefer immutable `bs://` ids; re-check `/app-automate/recent_apps` before reruns.
- **Shared naming & local tunnel:** Share one `browserStack.buildName` across native drivers. Enable `browserStack.local` only when required. Check device logs first for force-update/blank launches (often backend gate, not locator bug).

## Thermal & Emulator Guard (#8337, #8397)
- Prefer `<= 1080x2340` AVDs (e.g., `Pixel_5`) for `-gpu swiftshader_indirect` suites; never switch to `-gpu host` when discrete GPU VRAM is occupied by local LLMs.
- Pin `-cores 2..4`, `nice -n 10`, `taskset`, `MemorySwapMax=0`, Quickboot snapshots (`-no-snapshot-save` after seed), one live emulator (`pgrep '^qemu-system'`), and mandatory `EXIT` trap (`adb -s emulator-5554 emu kill`).
- Poll `sensors` (`Tctl`) every 30s: `SIGSTOP` > `88 C`, kill >= `92 C`, resume < `75 C`.
- Sync adopter skills via `install_shaft_agentic_tools.py repair --component shaft-skills` or `--sync-skills`.

## Batch-vs-Interactive Mobile Routing
| Lane | Mode | Lease Rule |
| --- | --- | --- |
| Local USB / AVD direct | Interactive/local | Resolve live `adb devices -l` / `emulator -list-avds`; zero guessed UDIDs |
| Managed single-Appium | Reusable lease | Check `GET /status` + `getprop sys.boot_completed`; stop forwarder PIDs on teardown |
| Cloud batch (BrowserStack/LT) | Batch upload | Validate live device catalog + immutable app id |
| Streaming / ChaosControl tunnel | Interactive | Share active lease; never spawn a duplicate Appium |

- **Do NOT use for** in-app gesture or mobile assertion syntax (route to [mobile-actions.md](mobile-actions.md) instead).

## Valid examples
- Run `shaft-cli setup doctor --profile MOBILE_ANDROID` and fix only reported gaps before launching one retry-0 smoke test.
- Run `python3 scripts/mobile/ios_ipa_acceptance.py --ipa path/to/app.ipa` to refuse unsigned, expired, or simulator-only builds before cloud upload.
- Select an `arm64-v8a` split APK for BrowserStack real devices or a universal/`x86_64` APK for local `x86_64` emulators via `scripts/mobile/android_apk_select.py`.

## Boundary
- English-only public text; list secret property key names only (no credentials, tokens, IPA contents, or client identifiers).
- Gate IPA/APK artifacts before upload via companion checks and follow [mobile session policy](../mobile-session-policy.md).

## Done Criteria
- [ ] Task matches this specialist's scope and cites verified live SHAFT APIs/commands.
- [ ] Required validation command or evidence check ran and passed (or exact blocker reported).
- [ ] Zero secrets, guessed identifiers, or unrelated file edits were introduced.
