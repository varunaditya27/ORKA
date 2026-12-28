<!-- markdownlint-disable MD033 -->
<div align="center">

<img src="branding/source/logo-banner.svg" alt="ORKA" width="100%" />

**Execution, not intention.**

*An Android execution engine that turns intent into action using exact alarms, context-aware responses, and local-first intelligence.*

![Min SDK](https://img.shields.io/badge/Min%20SDK-31-blue.svg)
![Compile SDK](https://img.shields.io/badge/Compile%20SDK-35-blueviolet.svg)
![Kotlin](https://img.shields.io/badge/Kotlin-2.3.20-orange.svg)
![License](https://img.shields.io/badge/License-Proprietary-red.svg)

</div>
<!-- markdownlint-enable MD033 -->

---

## 🎯 Why ORKA

Most task apps remind you.
ORKA intervenes.

It combines:

- **Natural-language capture** for low-friction input.
- **Deterministic scheduling** with adaptive/RL pathways.
- **Full-screen exact alarms** for execution pressure at the right moment.
- **On-device model workflow** for private, local-first operation.

---

## ✨ Product highlights

### 🚨 Execution-first reminders

ORKA uses `AlarmManager`-driven exact alarms and an action surface designed for momentum:

- `START_TASK`
- `MARK_DONE`
- `DISMISS_TASK`
- `ACKNOWLEDGE` (another reminder always follows while the task is open)
- context-sensitive options (reschedule/snooze/split), each elevated by the on-device model beyond its mechanical default
- acknowledgement trail for behavior profiling

### 🧠 On-device model (push once, build light)

The model is **not** bundled into the APK. Push `gemma-4-E4B-it.litertlm` to the device once via `adb push` (see Quick start below); ORKA detects it at that fixed path directly and runs inference through the LiteRT-LM Kotlin `Engine`/`Conversation` API (`com.google.ai.edge.litertlm:litertlm-android`) — no MediaPipe `LlmInference` dependency required.

- The model survives app reinstalls/updates — it's outside the app's own storage and outside the APK, so every subsequent `assembleDebug`/`installDebug` is a lightweight build.
- No manual model-path typing; ORKA re-checks automatically.
- Fallback parsing remains available if the model isn't present or fails to load.
- Inference runs on the GPU where that works and on the CPU otherwise. A driver that crashes the app is remembered and not tried again.
- No waiting is forced on you: "Don't wait" always takes the plain reading instead.
- Swapping between multiple pushed `.litertlm` files (e.g. to compare size/quality/latency) is config-driven from your PC — see `model_config.yaml.example` and `scripts/push_model.sh`, no on-device editing or rebuild required.

### 📱 OEM-aware reliability posture

ORKA includes setup guidance for aggressive OEM power policies (including OnePlus/OxygenOS) to reduce missed reminders in real-world conditions.

---

## 🗺️ System overview

```mermaid
flowchart LR
    User([User]) --> Capture[Capture]
    Capture --> Parser[Task Parser]
    Parser --> Confirm[Draft Confirmation]
    Confirm --> DB[(Room)]
    DB --> Scheduler[Scheduler Orchestrator]
    Scheduler --> Alarm[AlarmManager]
    Alarm --> AlarmUI[Full-screen Alarm UI]
    AlarmUI --> Feedback[Interaction Events]
    Feedback --> Scheduler
```

---

## 🚀 Quick start (ADB-first)

### ✅ Prerequisites

- Android Studio (latest stable)
- JDK 17+
- Android device/emulator on API 31+
- `adb` available in your shell

### 🛠️ 1) Build and install the app

```bash
./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

This APK does **not** contain the model, so it stays small and every rebuild/reinstall is fast.

### 📦 2) Push the model to the device — once

```bash
adb push gemma-4-E4B-it.litertlm /data/local/tmp/gemma-4-E4B-it.litertlm
```

You only need to do this once per device (it survives app reinstalls, since it lives outside
the app's own storage). If you rebuild/reinstall the app afterward, no re-push is needed.

To test multiple models side by side instead, copy `model_config.yaml.example` to
`model_config.yaml`, point `model_path` at whichever local `.litertlm` file you want to try, and
run `./scripts/push_model.sh` — it pushes (skipping the transfer if that file's already on the
device) and selects it as the active model in one step.

### 🎬 3) First launch behavior

- ORKA detects the pushed model at `/data/local/tmp/gemma-4-E4B-it.litertlm` automatically.
- Settings shows "Offline AI: On" once the model is found. If you push the file while the app is
  running, tap that row to look again.

---

## 🧪 Testing & verification

```bash
# Full JVM test suite, including end-to-end flows on the real screens (Robolectric)
./gradlew test

# App instrumentation tests (requires connected device/emulator)
./gradlew :app:connectedDebugAndroidTest

# Macrobenchmark & baseline profile modules
./gradlew :benchmark:assemble :baselineprofile:assemble
```

---

## 🔋 Device reliability checklist (OEM-focused: Xiaomi/Realme/OPPO/OnePlus)

For best reminder delivery on aggressive-power-management OEM skins (MIUI/ColorOS/OxygenOS):

1. Allow exact alarms.
2. Set battery usage for ORKA to **Unrestricted**.
3. Enable background/auto-launch permissions in OEM security settings.
4. Keep notifications enabled.

---

## 📚 Documentation map

- Product and usage (this file): `README.md`
- Engineering blueprint: [`ARCHITECTURE.md`](./ARCHITECTURE.md)

---

## 🧾 Status notes

- Distribution target: **personal ADB installs**
- Play Store delivery: **out of scope** for this workflow
- Model source of truth: pushed once to `/data/local/tmp/gemma-4-E4B-it.litertlm` on-device (never bundled into the APK); `model_config.yaml` can point at a different pushed file for side-by-side testing
- Verified stable on a real device (OPPO/ColorOS, API 36)

---

<!-- markdownlint-disable MD033 -->
<div align="center">

---

**⚡ ORKA: execution over intention.**

</div>
<!-- markdownlint-enable MD033 -->