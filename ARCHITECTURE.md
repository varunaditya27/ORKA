# ORKA Architecture

Deep engineering blueprint for ORKA's modular Android stack, execution runtime, and reliability pipeline.

---

## Table of contents

1. [Module graph](#1-module-graph)
2. [Data and state foundations](#2-data-and-state-foundations)
3. [On-device model pipeline (ADB-first)](#3-on-device-model-pipeline-adb-first)
4. [Parsing and draft generation](#4-parsing-and-draft-generation)
5. [Scheduling stack](#5-scheduling-stack)
6. [Alarm delivery and action surface](#6-alarm-delivery-and-action-surface)
7. [Diagnostics and OEM reliability](#7-diagnostics-and-oem-reliability)
8. [Testing strategy](#8-testing-strategy)
9. [Device matrix and operational posture](#9-device-matrix-and-operational-posture)

---

## 1. Module graph

ORKA is a strict multi-module Gradle project with downward dependency flow and UDF-oriented boundaries.

```mermaid
flowchart TB
  subgraph APP[App shell]
    A[app]
  end

  subgraph FEATURE[Feature modules]
    F1[onboarding]
    F2[capture]
    F3[tasks]
    F4[taskdetail]
    F5[archive]
    F6[settings]
    F7[diagnostics]
    F8[alarm]
  end

  subgraph DATA[Data engines]
    D1[parser]
    D2[scheduler]
    D3[behavior]
    D4[execution]
    D5[rl]
  end

  subgraph CORE[Core platform]
    C1[common]
    C2[model]
    C3[database]
    C4[designsystem]
    C5[testing]
  end

  A --> FEATURE
  FEATURE --> DATA
  DATA --> CORE
  FEATURE --> C4
```

### Architectural invariants

- UI speaks through `ViewModel` + `StateFlow`.
- Feature modules do not reach across peer feature internals.
- Domain contracts live in `core:model`.
- Infra details remain in data/core modules.

---

## 2. Data and state foundations

### Room persistence

- Task, reminder, and interaction records persist in `core:database`.
- Schedulers and alarms are built around stable task/reminder identity.
- The `reminders` table is the source of truth for alarms; `alarm_registry` only remembers what was
  handed to AlarmManager. A row moves from `SCHEDULED` to `FIRED`, `MISSED`, or `CANCELLED` and is
  then kept as history.
- Urgency is computed on read. A task's score depends on the time left, so a stored one goes stale.
- There is no destructive migration fallback: a missing migration fails loudly instead of deleting
  every task.

### DataStore preferences

- `UserSettings` persists onboarding completion and scheduler toggles. The two scheduler toggles are
  one "Smart timing" switch in the UI.
- Model metadata surfaces through `ModelInstallState` from `ModelInstaller`.

### Runtime state model

- Parsing state: `ParseMode` (`GEMMA`, `FALLBACK`, `ERROR`)
- Diagnostics state: capability + model + scheduler readiness
- Scheduling state: rule/adaptive/RL mode selection

---

## 3. On-device model pipeline (ADB-first)

This repository targets **personal ADB installs**, not Play distribution. The model is
deliberately kept out of the APK: it's pushed to the device once via `adb push`, and app
builds stay lightweight regardless of how often the app itself is rebuilt/reinstalled.

### Device-side placement (no build-time packaging)

- Source of truth: `adb push gemma-4-E4B-it.litertlm /data/local/tmp/gemma-4-E4B-it.litertlm`,
  a one-time manual step per device — not a Gradle task, not an APK asset.
- `/data/local/tmp` is a world-readable location outside any app's private storage, so it
  survives app reinstalls/updates and isn't duplicated on-disk by the app.
- No `noCompress`/asset-packaging config needed since the model never enters the build.

### First-run detection

- `CompanionKitModelInstaller.installBundledModelIfAvailable()` checks, in order: (1) a prior
  `installFromCompanionKit` copy already in app-private storage, (2) the adb-pushed file at
  `/data/local/tmp`. The pushed file is used **directly** (no copy) — duplicating a multi-GB
  file into app storage would waste that much disk again for no benefit.
- `ModelInstallState` transitions to `READY` once either location is found, `NOT_INSTALLED`
  otherwise (with a message telling the user the exact `adb push` command to run).
- `DefaultTaskParser.parse()` re-runs this cheap detection (just `exists()`/`length()`, no I/O
  over the model bytes) on every parse call, so a model pushed after the app is already running
  is picked up on the next capture without needing a restart.
- Settings exposes status + a manual retry action, without requiring path entry.

### Inference pipeline

- Runs on `com.google.ai.edge.litertlm:litertlm-android`'s Kotlin `Engine`/`Conversation` API
  (successor to MediaPipe `LlmInference`, which is now maintenance-only and does not gain
  new capabilities).
- `LanguageModel` owns the one model the app shares, behind the small `ModelLoader`/`LoadedModel`
  interfaces (implemented by `LiteRtModelLoader`), so tests can put any kind of model in the real app.
- Loading runs in its own scope: whoever waits for it can stop waiting without throwing it away. It
  starts whenever the app comes to the front, as it can take minutes for a multi-gigabyte file.
- **GPU → CPU.** No NPU attempt: that needs vendor libraries the app doesn't ship and a model compiled
  for the exact chip. The GPU needs the `<uses-native-library>` entries in the manifest; without them
  Android hides the driver and everything silently runs on the CPU.
- `BackendGuard` writes a note to disk while native code runs. If the process dies, the next start
  asks `ApplicationExitInfo` why, and drops a backend that crashed it (or ran out of memory twice).
  Otherwise a bad driver would crash the app on every launch.
- A model that couldn't start is not tried again until the user taps "Offline AI" in Settings, which
  shows the engine's real state rather than the presence of a file.
- `maxNumTokens` is 4096 for prompt and answer together. The longest prompt is about 1,300 tokens, and
  the memory is set aside whether it is used or not.
- Sampling is greedy (`topK = 1`, `temperature = 0`): the answers are data, not prose.
- Replies are streamed and stopped at the first complete JSON value, or after 6,000 characters.
- One reply at a time. An unasked suggestion (snooze length, clarification time) never loads the
  model, and is dropped as soon as something is asked for.
- Two failed replies in a row replace the engine once; if the new one fails too, it is given up on.
- The answer schema leaves out everything that is null or already known, and `ModelJson` accepts what
  small models really write: numbers as text, trailing commas, wrapper objects, chatter, missing or
  wrong offsets.
- Every Gemma call site (parse, split, reschedule, snooze, clarification) sends its static
  rules/schema/examples as a proper `ConversationConfig.systemInstruction`, not mixed into the
  same message as the per-call dynamic details — models commonly weight system-role content
  differently than same-turn user content.
- `model_config.yaml` (PC-side, gitignored — see `model_config.yaml.example`) can point at a
  different pushed `.litertlm` file for side-by-side evaluation; `scripts/push_model.sh` pushes
  it (skipping the transfer if an identical file is already on-device) and writes the on-device
  selector file `CompanionKitModelInstaller` checks with the highest priority.
- `DefaultTaskParser.parse()` only attempts Gemma inference when the installed model file is
  above a minimum valid size threshold (10MB) — a corrupt/placeholder file transparently falls
  back to the regex parser instead of silently reporting `ParseMode.GEMMA` without ever loading
  a model.

- A reply is capped at 60 seconds by a watchdog that calls `Conversation.cancelProcess()`. A plain
  `withTimeout` can't interrupt native code; if even the watchdog can't, the model is given up on.
- Every wait can be cut short: "Don't wait" while reading or splitting, "Pick a time" or "Back" while a
  time is being found. The deterministic answer is used instead.

### Backup stance

- Runtime model copy (`files/model`) remains excluded from backup and transfer rules
- Prevents oversized backup payloads and restore inconsistencies
- The task database is **not** excluded — a personal task manager that discarded every task,
  reminder, and interaction history entry on backup/restore or device migration would defeat
  its own purpose; reminders past their fire time are safely pruned and future ones re-armed by
  `AlarmRefreshWorker`/`OrkaBootReceiver` regardless of restore timing

---

## 4. Parsing and draft generation

`DefaultTaskParser` prefers Gemma-backed extraction when the on-device model is ready, with a
deterministic regex/heuristic parser as the always-available fallback and confidence hints in
either mode.

```mermaid
sequenceDiagram
  participant U as User Input
  participant P as TaskParser
  participant V as Draft Validator
  participant C as Capture UI

  U->>P: Raw natural-language task
  P->>P: Infer deadline/category/effort
  P->>P: Cross-check model time against regex time
  P-->>C: TaskDraft + ParseMode
  C->>V: Validate before confirm
  V-->>C: ValidationResult
```

### Parse-mode semantics

- `GEMMA`: the on-device model is ready and its response parsed into a valid draft
- `FALLBACK`: model unavailable/too small, or its response failed to parse — the deterministic
  regex/heuristic parser produced the draft instead

### Guarantees

- Every draft either has a time in the future or asks for clarification with a reason the UI has a
  question for. Model output that satisfies neither is repaired or rejected.
- `FallbackTaskParser` matches whole words, prefers explicit clock times over day parts ("tomorrow
  morning at 8" is 8:00), and prefers the day attached to "by"/"on" over one merely mentioned.
- When the regex parser read a clear time and the model disagrees, the deadline is flagged for
  review; neither reading is silently preferred.

> Gemma also elevates task splitting, rescheduling, snooze duration, and clarification deadline
> suggestions beyond their mechanical defaults (see `DefaultTaskSplitter`,
> `DefaultTaskRescheduleAdvisor`, `DefaultTaskSnoozeAdvisor`, `DefaultTaskClarificationAdvisor` in
> `data:parser`) — each validates the model's response and falls back to its own deterministic
> default whenever the model isn't ready or the suggestion doesn't parse, exactly like parsing
> itself.

---

## 5. Scheduling stack

ORKA orchestrates reminders through layered policies:

1. **Rule-based baseline**
   - reminder ladder counted back from the deadline, ending with the last sensible start for the
     estimated effort and a final hour; rungs already in the past are dropped, not fired late
   - task reminders avoid 23:00-07:00 where the deadline allows
2. **Adaptive mode**
   - behavior-profile adjustments once 12 interactions exist
3. **RL mode**
   - enabled when trainer readiness reaches `Ready`: 40 interactions, 10 completions, and at least
     one training run
   - each step is "waited this long, then this happened", starting at capture; completion rewards go
     to the wait that preceded them
   - abstains (falling back to the policies above) when no delay fits or none is expected to help
   - its pick is followed by the last sensible start and reminders 15 and 5 minutes before

`SchedulerOrchestrator` chooses mode and persists resulting reminder timelines. It also owns snoozing
(later reminders are kept) and rescheduling (always lands in the future), so the alarm and detail
screens can't drift apart.

---

## 6. Alarm delivery and action surface

### Delivery path

- Exact alarms are registered via platform alarm services.
- Alarm UI is full-screen and action-driven (not passive notification-only).

- `ReminderDelivery` decides whether a firing alarm still means anything: deleted reminders and
  finished tasks stay silent. It also records the previous alarm as `IGNORE` if nobody reacted.
- Alarms are re-armed on boot, app update, exact-alarm permission changes, app launch, and every six
  hours. If reminders were missed meanwhile, the latest one per open task is delivered right away.
- The notification is ongoing, so whatever withdraws a reminder also removes its notification.
  Tapping it opens the alarm screen, which has every answer including "Got it".
- The channel plays the phone's alarm tone with ringtone usage: loud and long like a call, vibrating
  only on vibrate, and silent on silent.
- `AlarmActivity` has a task stack of its own, so answering returns to whatever app was in use.
- An event whose end has passed is closed by itself; only unfinished work becomes overdue.

### Action composition

Action surface is deterministic and bounded:

- start
- completion
- dismiss
- acknowledgement
- context action (snooze/reschedule/split — each Gemma-elevated beyond its mechanical default,
  with a validated-response-or-fallback discipline identical to parsing itself). Split is offered for
  tasks only, never events. "Change deadline" shows the proposed time and a picker before applying.

This keeps runtime behavior predictable and testable under high urgency scenarios.

---

## 7. Diagnostics and OEM reliability

`DiagnosticsRepository` aggregates:

- exact alarm permission readiness
- notification availability (app-level toggle)
- alarm channel readiness (channel-level — a user can mute/downgrade just this one notification
  channel while leaving the app's notifications on overall; checked independently of the
  app-level toggle above)
- battery optimization posture
- OEM action requirement
- model availability
- RL readiness and active scheduler mode

### OEM detection posture

OEM action-required handling includes:

- Xiaomi
- Realme
- OPPO
- OnePlus / OPlus

This powers setup guidance for aggressive process management environments.

---

### Interface

ORKA is dark only. The rules live in `core:designsystem`:

- **Black, silver, electric blue**, as in the logo. Black is the ground of every screen. `Silver` is
  for numbers and main actions. The blue wave (`ElectricWave`) belongs to the New task button.
- **Light is time.** `Modifier.litField` fills from the left as time runs out and reaches the right
  edge at the deadline. `TimeLight.fill` puts every task on the same logarithmic scale, so the edges
  down the list show the shape of the days ahead. `TimeLight.at` picks the colour: steel for far off,
  blue this week, cyan today, red once late. It is the same on a row, its detail screen, its alarm
  and the suggested times. `TimeLightTest` holds it to readable contrast.
- **Light means nothing else.** Screens that aren't about a deadline are plain black.
- **Still unless something is happening.** Light moves only while an alarm rings or ORKA reads a task.
- **One family, Bricolage Grotesque**, in a text and a display cut (SIL Open Font License, see
  `branding/`). The largest sizes are kept for time, and give way on narrow phones.
- **Ending a task can be undone.** Finishing or cancelling takes one tap, so Reopen takes one too.
- **Direction carries meaning.** Tabs slide sideways; a task comes up from below and goes back down.
- **Plain words, said once.** No implementation terms on screen, and no label for what is obvious.
- Animations follow the system's "remove animations" setting.

---

## 8. Testing strategy

### Unit level

- JUnit4 + Truth + coroutines-test
- fake-first contracts via `core:testing`
- deterministic time/control with dispatcher rules
- invariant tests: 60,000 generated inputs for the parser, 20,000 generated tasks for the schedulers
- `AppFlowTest` runs the real activities, Hilt graph, and Room database on the JVM via Robolectric

### Integration/instrumentation level

- Parser/installer behavior in android tests
- app flow coverage in compose instrumentation suites
- room DAO validation in `core:database` android tests
- room schema migration validation via `MigrationTestHelper` (`OrkaDatabaseMigrationTest`),
  covering each registered migration plus the full chain from the oldest supported version

### Performance gates

- baseline profile module
- macrobenchmark module

---

## 9. Device matrix and operational posture

Given OEM power-management variance, ORKA validates behavior against mixed vendor policies.

| Vendor family | Risk profile | Operational expectation |
| --- | --- | --- |
| Pixel (AOSP-like) | Low | Standard exact-alarm + notification setup |
| Samsung (One UI) | Medium | Additional battery/deep-sleep allowlisting |
| OnePlus/OPlus (OxygenOS) | Medium-High | Background/auto-launch + unrestricted battery |
| Xiaomi/MIUI | High | OEM autostart/background allowances required |
| OPPO/Realme (ColorOS) | High | Aggressive kill mitigation via OEM settings |

Validated on a real OPPO/ColorOS device (API 36): onboarding correctly surfaces OEM-specific
guidance, state-aware capability checks (exact alarms/notifications/battery/OEM) reflect real
device state, and the device-pushed model is detected and loaded successfully.

---

Engineered for deterministic execution under real-world Android constraints.