<div align="center">

# Offline AI

What the language model is asked, how it is kept in check, and what happens when it fails.

</div>

ORKA uses Gemma 4 (`gemma-4-E4B-it.litertlm`) through LiteRT-LM, on the phone. The model is optional.
[`RUNNING.md`](RUNNING.md#1-copy-the-language-model-to-the-phone) explains how to install it. It is never part of the APK, and
the release build stops if one is found inside.

<p align="center"><img src="diagrams/offline-ai.svg" alt="If the model is ready it answers, and its reply is stopped at the first complete answer. The reply is read leniently and then checked. If the model is missing, cannot start, takes too long, is skipped by the user, or gives nothing usable, the plain rules answer instead." width="100%"></p>

<p align="center"><sub>One question. Every step has a way to the plain rules, so there is always an answer.</sub></p>

## What it is asked

| Question | Asked when | Accepted if | Otherwise |
|---|---|---|---|
| What is this sentence? | Next is tapped | Each draft has a title, and a future time or a reason for not having one | The rule-based reader |
| When could this be due? | The sentence had no usable time | Within the next 30 days | The fixed answers alone |
| When could this move to? | Suggest a time, or Change deadline | In the future, and at most 14 days after today or the old deadline | The next day it is still ahead, at the same time |
| How would you split this? | Split in two | Two titles, with a total near the original effort | Part 1 and part 2, half each |
| How long to snooze? | An alarm rings | 5 to 120 minutes, or 60 to 360 for the long snooze | 30 minutes, or 3 hours |

The second and the last are **suggestions**: nobody asked for them. They never cause the model to be loaded, they never
delay a button, and they are dropped as soon as something else is asked.

## Keeping it in check

- **Always the likeliest word.** Sampling is greedy (`topK = 1`, temperature 0). The answers are data, not prose.
- **Short questions, short answers.** Fields that do not apply are left out. Prompt and answer share 4,096 tokens.
- **Stopped when it has answered.** The reply is streamed and ends at the first complete JSON value, or after 6,000
  characters.
- **Read leniently.** Numbers written as text, trailing commas, wrapper objects, surrounding chatter and odd time formats
  are all understood (`ModelJson.kt`).
- **Checked against the rules.** If the rule-based reader found a clear time and the model a different one, the summary
  asks which is right. Neither is silently preferred.

## Loading

The model starts loading when the app comes to the front. A model this size can take from seconds to minutes the first
time. Settings shows the real state:

| Settings says | Meaning |
|---|---|
| Not installed | No readable model file was found. Tapping looks again |
| Getting ready... | It is being loaded. The rules answer if you do not want to wait |
| On | It is in memory and answering |
| Couldn't start | It will not run on this phone, or stopped working. Tapping tries again |

The GPU is tried first, then the CPU with up to four threads. The GPU needs the two `uses-native-library` entries in
`AndroidManifest.xml`. Without them Android hides the driver, and everything quietly runs on the CPU.

## When it goes wrong

| Problem | What ORKA does |
|---|---|
| It takes long | "Don't wait" appears after two seconds and takes the rule-based answer |
| It takes longer than 60 seconds | The reply is stopped and the rules answer |
| It never comes back, even when told to stop | It is given up on until the app restarts |
| Two replies in a row fail | The engine is replaced once. If the new one fails too, it is given up on |
| It cannot start | It is not tried again until you tap Offline AI in Settings |
| It crashes the whole app | The next start asks Android why the app ended, and skips the GPU or CPU that caused it |
| It uses up the memory | The same, from the second time |

## In the code

| File in `data/parser` | Role |
|---|---|
| `LanguageModel.kt` | One shared model: loading, taking turns, time limits, giving up |
| `LiteRtModelLoader.kt` | LiteRT-LM itself, and `BackendGuard`, which remembers crashes |
| `ModelJson.kt` | Finding and reading JSON in whatever the model wrote |
| `GemmaTaskResponse.kt` | Turning a reply into drafts the app can rely on |
| `ParserModule.kt` | The prompts, the advisers and finding the model file |
| `FallbackTaskParser.kt` | The rule-based reader |
