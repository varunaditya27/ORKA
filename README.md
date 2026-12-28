<p align="center"><img src="branding/banner.svg" alt="ORKA: a silver fin over a blue wave, and the name, on black. Blue light enters from the left and stops at a bright slanted edge." width="100%"></p>

<div align="center">

# ORKA

**Execution, not intention.**

An Android app that turns one sentence into a task, and then makes sure you do it. It rings, it asks for an answer,
and it runs entirely on your phone.

[![Android build](https://github.com/varunaditya27/ORKA/actions/workflows/android.yml/badge.svg?branch=main)](https://github.com/varunaditya27/ORKA/actions/workflows/android.yml) ![Status: personal use](https://img.shields.io/badge/status-personal%20use-0a5cf5) ![Android 12 or later](https://img.shields.io/badge/Android-12%2B-12151f) ![Kotlin 2.3](https://img.shields.io/badge/Kotlin-2.3-12151f) ![Licence: proprietary](https://img.shields.io/badge/licence-proprietary-6f7b92)

</div>

## Why

Most task apps collect intentions. You type "submit the lab record", a small notification passes by at some point, and
the list grows.

ORKA is built around the moment something has to happen. You write a sentence, it works out the time, plans the
reminders and rings with a full-screen alarm. The alarm wants an answer: start, done, later, move it, or cancel it.
Every answer changes what happens next, so an open task is never quietly forgotten.

<table>
<tr>
<td width="25%"><img src="docs/images/tasks.jpg" alt="The task list: each task is a bar lit from the left. An assignment two hours late is fully red, hostel fees due in nine hours are more than half lit in blue, and a club budget ten days away is a grey sliver." width="100%"></td>
<td width="25%"><img src="docs/images/question.jpg" alt="A sheet asking By when, with Tomorrow at 9:00 AM, End of this week and Pick a time." width="100%"></td>
<td width="25%"><img src="docs/images/confirm.jpg" alt="The summary of Prepare for the OS exam: a prep task and an event, due Friday at 10:00 AM, with four reminders that can each be removed." width="100%"></td>
<td width="25%"><img src="docs/images/alarm.jpg" alt="The alarm: 9 hours left, Pay the hostel fees, and the buttons Start, Snooze 30m, Done, Got it and Cancel task." width="100%"></td>
</tr>
<tr>
<td align="center"><sub><b>Tasks.</b> The light is the time left.</sub></td>
<td align="center"><sub><b>A question.</b> Asked only when the sentence gives no usable time.</sub></td>
<td align="center"><sub><b>Before saving.</b> Every reminder can be removed.</sub></td>
<td align="center"><sub><b>The alarm.</b> It wants an answer.</sub></td>
</tr>
</table>

## Principles

- **An alarm, not a notification.** It covers the screen, also over the lock screen, and sounds like a call. A phone on
  vibrate only vibrates, and a silent one stays silent.
- **ORKA sends nothing.** It does not ask for the internet permission: the language model, the database and everything
  learned about your habits work on the device. Android's own backup, if you use it, includes your tasks.
- **The model helps, the rules check.** ORKA is complete without a language model. With one, sentences are read better
  and suggestions fit better, and every answer it gives is checked before it is used.
- **No waiting is forced on you.** While the model works there is always a way past it.
- **Nothing moves without you.** Times are shown before they are saved, and suggested times before they are applied.
- **Light is time.** Light fills a task from the left as its deadline comes closer. It means nothing else.

## What is inside

- **Capture.** One sentence, such as "Study for the OS exam on Monday at 10am". Preparing for something becomes two
  linked entries, the work and the event. With the model, several things in one sentence become several tasks.
- **Reminders.** Planned backwards from the deadline, around the work it takes and away from the night. Exams, travel,
  calls and meetings each have their own rhythm.
- **The alarm screen.** Start, Done, Got it and Cancel task are always there. The fifth button depends on the time left:
  snooze, split in two, or change the deadline.
- **Smart timing.** After enough answers, reminders move earlier or later to suit how you respond, and later a small
  policy trained on the phone chooses the wait.
- **Alarm check.** Shows what would keep an alarm from reaching you and leads to the setting that fixes it.

The rules behind all of this are in [`docs/REMINDERS.md`](docs/REMINDERS.md).

## Architecture

<p align="center"><img src="docs/diagrams/architecture.svg" alt="A sentence is read by the on-device model or, without one, by the plain reader. The checked task is saved in Room. The scheduler plans its reminders and hands them to Android's AlarmManager. The alarm screen offers a few answers, and each answer goes back to the scheduler and into the behaviour profile that shapes later plans." width="100%"></p>

<p align="center"><sub>The loop. Work leaves it only when it is done or cancelled; an event also when it is over.</sub></p>

ORKA is written in Kotlin with Jetpack Compose, Hilt, Room and WorkManager, in 21 Gradle modules. The model runs through
Google's LiteRT-LM. [`ARCHITECTURE.md`](ARCHITECTURE.md) explains the reasoning.

## Install it

You need a phone on Android 12 or later. The APK does not contain the language model: the app is about 55 MB, the model is
several gigabytes, and each is installed and updated by itself.

1. **Copy the model to the phone, once.** This step is optional, as ORKA works without a model. Download
   [`gemma-4-E4B-it.litertlm`](https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm) to a computer, connect the
   phone with USB debugging on, and run:

   ```bash
   adb push gemma-4-E4B-it.litertlm /data/local/tmp/
   ```

2. **Install the APK.** Download the newest `orka-*.apk` from the
   [releases page](https://github.com/varunaditya27/ORKA/releases) and open it on the phone, or run
   `adb install -r orka-*.apk`.
3. **Open ORKA,** allow what it asks for, and check that Settings shows **Offline AI: On**.

[`docs/RUNNING.md`](docs/RUNNING.md) has the details, the settings that OnePlus, OPPO, realme and Xiaomi phones need, and
how to build ORKA yourself.

## Status

A working app for personal installs, not a Play Store release. The debug and release builds succeed and 212
tests pass on the computer, including runs of the real screens with a scripted model that is good, slow, confused or
broken. This version has not yet been checked on a phone with the real model, and it works in Indian Standard Time only.
[`docs/KNOWN-LIMITS.md`](docs/KNOWN-LIMITS.md) lists what is missing or unproven.

## Documentation

| Document | What it covers |
|---|---|
| [`ARCHITECTURE.md`](ARCHITECTURE.md) | The modules, how data flows, and the decisions with their reasons |
| [`docs/RUNNING.md`](docs/RUNNING.md) | Adding the model, installing the APK, phone settings, building, releases, and common problems |
| [`docs/REMINDERS.md`](docs/REMINDERS.md) | How a sentence becomes a time, when alarms ring, and what each answer does |
| [`docs/OFFLINE-AI.md`](docs/OFFLINE-AI.md) | The language model: what it is asked, how it is kept in check, and what happens when it fails |
| [`docs/DESIGN-SYSTEM.md`](docs/DESIGN-SYSTEM.md) | Light, colour, type, motion and wording |
| [`docs/KNOWN-LIMITS.md`](docs/KNOWN-LIMITS.md) | What does not work yet, works only partly, or has not been tested |

When code and a document disagree, the code is right, and the document is fixed in the same change.

## Licence

The code is proprietary: it can be read here, but no permission to use or redistribute it is given. The Bricolage
Grotesque typeface is under the [SIL Open Font Licence](branding/BricolageGrotesque-OFL.txt). The language model is
Google's, is not part of this repository, and has its own licence.

<p align="center"><img src="branding/footer.svg" alt="Execution, not intention." width="100%"></p>
