<div align="center">

# Running ORKA

From an empty phone to an alarm that rings.

</div>

The app and the language model are separate on purpose. The APK is about 55 MB and is updated often. The model is several
gigabytes and is copied to the phone once. ORKA finds it there, and works without it if it is missing.

## What you need

| Need | Why | Check |
|---|---|---|
| A phone on Android 12 or later | ORKA uses alarm features from that version on | Settings, About phone |
| A computer with `adb` | Only for the language model. It is part of Android's [platform tools](https://developer.android.com/tools/releases/platform-tools) | `adb version` |
| USB debugging on the phone | The same | `adb devices` lists the phone |
| Several gigabytes free on the phone | The same | none |

## 1. Copy the language model to the phone

Optional. Without it ORKA reads sentences with its own rules.

1. Download `gemma-4-E4B-it.litertlm` from
   [`litert-community/gemma-4-E4B-it-litert-lm`](https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm).
2. Copy it to the phone. Keep the file name: ORKA looks for exactly this one.

   ```bash
   adb push gemma-4-E4B-it.litertlm /data/local/tmp/
   ```

3. Check that all of it arrived. The size has to match the file on the computer.

   ```bash
   adb shell ls -l /data/local/tmp/gemma-4-E4B-it.litertlm
   ```

This is needed once. The model stays when ORKA is updated or removed. To get the space back, delete it with
`adb shell rm /data/local/tmp/gemma-4-E4B-it.litertlm`.

## 2. Install the APK

Download the newest `orka-*.apk` from the [releases page](https://github.com/varunaditya27/ORKA/releases). Open it on the
phone and allow the browser or file app to install apps, or install it from the computer:

```bash
adb install -r orka-*.apk
```

Releases marked **Pre-release** come from the `orka-v2` branch and are there to be tried first. Every release is signed with
the same key, so a new one installs over the old one and keeps your tasks. `SHA256SUMS.txt` lets you check a download.

Open ORKA. Settings shows "Getting ready..." and then **Offline AI: On**. If the model was copied while ORKA was open, tap
**Offline AI** to look again.

## 3. Allow what alarms need

ORKA asks for these the first time. **Settings, Alarm check** shows them again later.

| Switch | Without it |
|---|---|
| Notifications | No alarm appears at all |
| Ring on time | Android may delay an alarm |
| Show on lock screen | The alarm is only a notification |
| Run in background | Android may stop ORKA before the alarm |

Some phones also close apps by themselves. The names of the settings differ between versions:

| Phone | Also set |
|---|---|
| OnePlus, OPPO, realme | Allow auto-launch, and set battery use to unrestricted |
| Xiaomi, Redmi, POCO | Allow autostart, and set battery saver to no restrictions |
| Samsung | Add ORKA to the apps that never sleep |

## 4. Check that it works

1. Add a task that is due in 20 minutes.
2. Lock the phone. The first alarm comes about halfway.
3. It should cover the lock screen and ring. If not, open **Alarm check**.

## Build it yourself

You need JDK 17 or later and the Android SDK with platform 35, which Android Studio installs.

```bash
git clone https://github.com/varunaditya27/ORKA.git
cd ORKA
./gradlew :app:installDebug
```

The debug app (`com.orka.app.debug`) is installed next to the released one (`com.orka.app`). They have separate tasks and
share the model.

To compare several models, copy `model_config.yaml.example` to `model_config.yaml`, set `model_path` to a file on your
computer, and run `./scripts/push_model.sh`. It copies the file if needed and makes it the active one.

## Tests

```bash
./gradlew testDebugUnitTest               # 212 tests, no phone needed
./gradlew :app:lintDebug                  # Android lint
./gradlew :app:connectedDebugAndroidTest  # needs a phone or an emulator
./gradlew :benchmark:assemble             # builds the speed measurements
```

The tests that run the real screens use Robolectric. Gradle downloads its Android image (200 MB) the first time.

## Releases

GitHub Actions does this work ([`.github/workflows/android.yml`](../.github/workflows/android.yml)):

| Event | What runs | What is published |
|---|---|---|
| Pull request | Tests, lint, and a release build | Nothing |
| Push to `orka-v2` | The same, signed | A pre-release |
| Push to `main` | The same, signed | The latest release |

Changes to documents alone build nothing. Versions are numbered by the run, such as 1.0.42. Before publishing,
[`scripts/verify_apk.sh`](../scripts/verify_apk.sh) stops the release if the APK contains a language model, asks for the
internet permission, is larger than 120 MB, or is not signed.

**The signing key** has to be made once, by the owner of the repository. It needs `keytool` (from the JDK), `openssl` and the
[GitHub CLI](https://cli.github.com), signed in:

```bash
./scripts/create_signing_key.sh
```

It keeps the key in `~/.orka-signing` and stores it in the repository's secrets. Copy that folder somewhere safe. If the key
is lost, new versions can no longer be installed over the old ones, and removing the app removes its tasks. Until the key
exists, the workflow tests and builds but publishes nothing.

## Common problems

| Problem | Fix |
|---|---|
| "App not installed" | An ORKA signed with another key is on the phone. Removing it also removes its tasks |
| Offline AI says "Not installed" after copying | Check that the file is complete and readable: `adb shell ls -l /data/local/tmp`. Then tap the row |
| Offline AI says "Couldn't start" | Tap it to try again. If it stays, the phone may lack the memory for this model |
| The first reading takes minutes | The model is being loaded. Tap "Don't wait" to go on without it |
| The alarm makes no sound | The phone is on silent or vibrate, or the "Alarms" notification channel is muted |
| Alarms come late or not at all | Open Alarm check, then the phone settings in step 3 |
| The build runs out of memory | Close other programs, or add `--max-workers=1` |
