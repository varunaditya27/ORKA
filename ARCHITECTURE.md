<div align="center">

# Architecture

How ORKA fits together, and why it is built this way.

</div>

## Table of contents

1. [Overview](#1-overview)
2. [Modules](#2-modules)
3. [Data](#3-data)
4. [From sentence to alarm](#4-from-sentence-to-alarm)
5. [The language model](#5-the-language-model)
6. [Alarms that survive](#6-alarms-that-survive)
7. [Testing](#7-testing)
8. [Decisions and their reasons](#8-decisions-and-their-reasons)

## 1. Overview

<p align="center"><img src="docs/diagrams/architecture.svg" alt="A sentence is read by the on-device model or, without one, by the plain reader. The checked task is saved in Room. The scheduler plans its reminders and hands them to Android's AlarmManager. The alarm screen offers a few answers, and each answer goes back to the scheduler and into the behaviour profile that shapes later plans." width="100%"></p>

ORKA is one loop. A sentence becomes a task, the task gets reminders, a reminder rings, and the answer decides what
happens next. Two rules shape the code:

- **Every step has a version that needs no model.** The language model can improve reading, splitting, moving and
  snoozing. It is never the only way to do any of them.
- **The database is the truth.** Android forgets alarms on a reboot, an update or a force stop. ORKA can rebuild all of
  them from its own tables.

## 2. Modules

<p align="center"><img src="docs/diagrams/modules.svg" alt="The app module depends on eight feature modules, which depend on five data modules, which depend on five core modules. The benchmark and baseline profile modules measure the app from outside." width="100%"></p>

| Module | Owns |
|---|---|
| `app` | The two activities, navigation, the bottom bar, start-up work |
| `feature:*` | One screen each: its Compose UI and its `ViewModel` |
| `data:parser` | Reading sentences, the language model, and the four advisers that use it |
| `data:scheduler` | When reminders happen: rules, habits, snoozing, moving |
| `data:execution` | AlarmManager, the receivers, notifications, settings, the alarm check |
| `data:behavior` | The task repository and the behaviour profile |
| `data:rl` | The timing policy trained on the phone |
| `core:model` | Domain types and the interfaces the modules share |
| `core:database` | Room tables, queries and migrations |
| `core:designsystem` | Theme, type, `litField` and the shared components |
| `core:common` | Time formatting and urgency |
| `core:testing` | Fakes and fixtures |

Feature modules do not use each other. Screens read `StateFlow` from their `ViewModel` and call methods on it.

## 3. Data

Room holds five tables (schema version 4):

| Table | Holds |
|---|---|
| `tasks` | Each task or event, open or finished |
| `reminders` | Every reminder, planned or past, with its state |
| `interactions` | Every answer to an alarm and every change made on a task's page |
| `behavior_profile` | Counts and rates worked out from the answers |
| `alarm_registry` | What was handed to AlarmManager |

- A reminder moves from `SCHEDULED` to `FIRED`, `MISSED` or `CANCELLED`, and is then kept as history.
- Urgency is worked out when tasks are read. It depends on the time left, so a stored value goes stale.
- There is no destructive migration. A forgotten one fails loudly in development instead of deleting every task.
- Settings live in DataStore. The trained timing policy is a small text file in the app's private storage.
- Backups include tasks and history. They leave out the model file and the notes about which graphics driver worked,
  because both belong to one phone.

## 4. From sentence to alarm

1. **Read.** `DefaultTaskParser` asks the model if it is ready and always runs `FallbackTaskParser`, a rule-based reader.
   If the rules found a clear time and the model a different one, the screen asks "Is this time right?".
2. **Ask.** A draft either has a future time or a reason for not having one, and each reason has its question. Separate
   tasks from one sentence are asked about one by one. Preparation and its event share one answer.
3. **Show.** The summary lists the exact reminders that will be saved. Removed ones stay removed.
4. **Plan.** `SchedulerOrchestrator` chooses the plan and is the only code that writes reminders, so the alarm screen and
   the task page cannot drift apart.
5. **Ring.** `ReminderDelivery` decides whether a firing alarm still means anything. Deleted reminders and finished tasks
   stay silent.
6. **Learn.** The answer is recorded. If an alarm got no answer, that is recorded when the next one rings.

The rules for times, plans and answers are in [`docs/REMINDERS.md`](docs/REMINDERS.md).

## 5. The language model

`LanguageModel` owns the one model the app shares. It sits behind two small interfaces, `ModelLoader` and `LoadedModel`,
which `LiteRtModelLoader` implements. Tests put a scripted model behind the same interfaces and run the whole app on it.

Loading runs on its own, so whoever waits for it can stop waiting without throwing it away. One reply is written at a
time, and a suggestion nobody asked for gives way to a question someone did. The full behaviour, with the limits and the
failure cases, is in [`docs/OFFLINE-AI.md`](docs/OFFLINE-AI.md).

## 6. Alarms that survive

- Exact alarms are set with `setExactAndAllowWhileIdle`. If the permission is taken away, ORKA falls back to inexact ones,
  because a late reminder is better than none.
- All alarms are set again after a reboot, an app update or a change of the exact-alarm permission, whenever the app is
  opened, and every six hours. If reminders were missed meanwhile, the latest one of each open task is delivered at once.
- The alarm screen has a task stack of its own. Answering returns to the app that was in use, not to ORKA.
- The notification stays until the alarm is answered, and tapping it opens the alarm screen. Whatever withdraws a
  reminder removes its notification too.
- An event closes itself when its end has passed. Only unfinished work becomes late.

## 7. Testing

211 tests run on the computer with `./gradlew testDebugUnitTest`.

| Tests | What they prove |
|---|---|
| Unit tests | Each rule by itself, with a regression test for each bug found |
| Invariant tests | 60,000 generated sentences and 20,000 generated tasks never produce a crash, a past reminder or an unusable plan |
| `AppFlowTest`, `EveryButtonTest` | The real activities, dependency graph and database, driven by taps |
| `ModelFlowTest` | The same app with a scripted model: good, slow, confused, failing, or refusing to start |
| Device tests | Room queries and migrations, the parser and the main flow. They need a connected phone or emulator |

GitHub Actions runs them on every pull request, and on every push to `main` and `orka-v2`. It then builds a signed APK and
publishes it as a release ([`docs/RUNNING.md`](docs/RUNNING.md#releases)).

## 8. Decisions and their reasons

| Decision | Reason |
|---|---|
| The model is copied to the phone, not packed into the app | It is several gigabytes. Outside the app it survives reinstalls, and the APK stays near 55 MB. The release build fails if a model is inside |
| No internet permission | That ORKA sends nothing can be checked in the manifest instead of being taken on trust |
| GPU, then CPU, and no NPU | An NPU needs vendor libraries the app does not ship and a model compiled for the exact chip |
| Notes about crashing drivers are written to disk | A bad graphics driver takes the whole app down. Without a note, that would repeat on every launch |
| Model replies are read leniently and checked strictly | Small models often get the meaning right and the shape of the answer wrong |
| Suggested times are shown before they are applied | Moving a deadline without asking makes the list untrustworthy |
| The learned policy may abstain | Acting on weights that know nothing is worse than following the rules |
| Alarms use the ringtone channel, not the alarm channel | ORKA rings several times a day. A phone set to silent in a lecture should stay silent |
| Indian Standard Time everywhere | It is a personal app, and one fixed zone removes a class of date errors. The cost is in [`docs/KNOWN-LIMITS.md`](docs/KNOWN-LIMITS.md) |
