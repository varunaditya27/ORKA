<div align="center">

# Design system

Light, colour, type, motion and wording. The rules live in `core:designsystem`.

</div>

## Light is time

<p align="center"><img src="diagrams/time-light.svg" alt="Eight tasks as dark bars with light entering from the left: a grey sliver for thirty days away, half the width for about a day, almost full for forty minutes, and completely full and red for one that is late." width="100%"></p>

<p align="center"><sub>Drawn with the app's own numbers. The last day takes up half the width.</sub></p>

Light fills a task from the left as its time runs out and reaches the right edge at the deadline. Every task uses the same
scale, so the edges down the list show the shape of the days ahead. The same light appears on the task's page, on its
alarm and on suggested times.

- The width is logarithmic, because urgency is: `TimeLight.fill`.
- The colour follows the time left: cyan for hours, blue for days, steel for weeks, and red once late: `TimeLight.at`.
- Light means nothing else. Screens that are not about a deadline are plain black.
- `TimeLightTest` holds the text on it to readable contrast.

## Colour

The logo's three materials: black, a silver fin and an electric blue wave. ORKA is dark only.

| Token | Value | Use |
|---|---|---|
| `OrkaAbyss` | `#030711` | The ground of every screen |
| `OrkaGraphite` | `#12151F` | Sheets and dialogs |
| `OrkaFoam` | `#F3F6FB` | Text |
| `OrkaMist` | `#AAB3C5` | Quieter text |
| `Silver`, `SilverText` | White to `#B7C0CF` | The main button, large numbers and headings |
| `ElectricWave` | `#0B49E8` to `#7DEBFA` | The New task button only |
| `OrkaCyan` | `#3CC8F5` | Links, the open tab, what is on |
| `OrkaEmber` | `#FF8A5C` | What is late or has failed |

No surface is one flat colour. Large areas carry a gradient and a fine grain.

## Type

One family, Bricolage Grotesque, in a text cut and a display cut. The largest sizes are kept for time. They shrink
by up to 16 percent on narrow phones, and layouts hold at twice the normal text size.

## Buttons

| Emphasis | Looks like | Use |
|---|---|---|
| Primary | Silver, with one sharp corner like the logo's tail | The one main action |
| Secondary | Smoked glass | Real alternatives |
| Tertiary | Text only | Back, Cancel, Edit |

Touch targets are at least 48 dp. A press shrinks the button slightly and gives a short vibration. A button that cannot be
used yet is dimmed.

## Motion

- Still unless something is happening. The light moves only while an alarm is open or a sentence is being read.
- Direction has meaning: tabs slide sideways, a task rises from below and goes back down.
- Nothing on the page jumps when a button appears or changes. Its room is kept.
- Animations follow the system's "remove animations" setting.

## Wording

- Plain words, said once. No terms from the code, and no label for what is obvious.
- A button says what happens: "Move to Tue, 29 Dec at 11:00 AM", not "Confirm".
- A problem says what to do next: "Couldn't start. Tap to try again."
- Finishing or cancelling takes one tap, so Reopen takes one too.
