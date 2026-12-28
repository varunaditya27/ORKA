<div align="center">

# Running ORKA

From a fresh clone to an alarm that rings.

</div>

## What you need

| Need | Why | Check |
|---|---|---|
| JDK 17 or later | Builds the app | `java -version` |
| Android SDK with platform 35 | Builds the app. Android Studio installs it | `ls $ANDROID_HOME/platforms` |
| A phone on Android 12 or later | ORKA uses alarm features from that version on | Settings, About phone |
| USB debugging on the phone | Installs the app and copies the model | `adb devices` lists the phone |
| Several gigabytes free on the phone | Only for the language model | none |

## 1. Clone and install

```bash
git clone https://github.com/varunaditya27/ORKA.git
cd ORKA
./gradlew :app:installDebug
```

The debug app is installed as `com.orka.app.debug`. A release build (`./gradlew :app:assembleRelease`) is smaller but
unsigned, so it has to be signed before a phone accepts it.

## 2. Allow what alarms need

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

## 3. Add the language model

Optional. Without it ORKA reads sentences with its own rules.

1. Download `gemma-4-E4B-it.litertlm` from
   [`litert-community/gemma-4-E4B-it-litert-lm`](https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm).
2. Copy it to the phone. This is needed once, and it survives reinstalling the app.

   ```bash
   adb push gemma-4-E4B-it.litertlm /data/local/tmp/
   ```

3. Open ORKA. Settings shows "Getting ready..." and then "On". If ORKA was already open, tap **Offline AI** to look again.

To compare several models, copy `model_config.yaml.example` to `model_config.yaml`, set `model_path` to a file on your
computer, and run `./scripts/push_model.sh`. It copies the file if needed and makes it the active one.

## 4. Check that it works

1. Add a task that is due in 20 minutes.
2. Lock the phone. The first alarm comes about halfway.
3. It should cover the lock screen and ring. If not, open **Alarm check**.

## Tests

```bash
./gradlew testDebugUnitTest               # 211 tests, no phone needed
./gradlew :app:lintDebug                  # Android lint
./gradlew :app:connectedDebugAndroidTest  # needs a phone or an emulator
./gradlew :benchmark:assemble             # builds the speed measurements
```

The tests that run the real screens use Robolectric. It downloads an Android image the first time.

## Common problems

| Problem | Fix |
|---|---|
| Offline AI says "Not installed" after copying | Check that the file is complete and readable: `adb shell ls -l /data/local/tmp`. Then tap the row |
| Offline AI says "Couldn't start" | Tap it to try again. If it stays, the phone may lack the memory for this model |
| The first reading takes minutes | The model is being loaded. Tap "Don't wait" to go on without it |
| The alarm makes no sound | The phone is on silent or vibrate, or the "Alarms" notification channel is muted |
| Alarms come late or not at all | Open Alarm check, then the phone settings in step 2 |
| The build runs out of memory | Close other programs, or add `--max-workers=1` |
