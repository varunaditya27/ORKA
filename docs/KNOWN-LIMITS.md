<div align="center">

# Known limits and gaps

What does not work yet, works only partly, or has not been tested, as of 2026-12-28. Fixed items are not listed.

</div>

## Not tested on a phone

This version was tested on a computer only. An earlier version ran on an OPPO phone (ColorOS, API 36). Still to be checked:

- How fast and how accurate Gemma 4 is on a real phone, and whether the GPU is used there. The code that drives LiteRT-LM
  was run against the real library with Google's small test model, whose answers are meaningless. That desktop library
  often crashes by itself, so only some of those runs finished.
- How alarms ring, look on the lock screen and survive a night, on each brand of phone.
- Vibration, and whether animations are smooth.

## Language model

- LiteRT-LM offers a faster way of writing (multi-token prediction), which Google recommends for this model. ORKA does not
  use it yet.
- While it is loaded, the model takes up several gigabytes of memory. Android may close ORKA in the background because of
  it. Alarms still ring.
- Two separate tasks in one sentence are only recognised with the model. The rules read them as one.
- The model may give a wrong time that is not caught, when the rules found no clear time to compare it with.

## Time

- Everything is in Indian Standard Time. In another time zone, times are still read and shown in Indian time.
- The hours that Smart timing prefers, 9:00 AM to 9:00 PM, are fixed. They are not learned.
- The rules understand English, with a few Hindi words for parts of the day.

## Tasks

- A saved task cannot be edited, apart from its time. Cancel it and write it again.
- Moving an event does not move the preparation that is linked to it.
- There are no repeating tasks.
- A task that passes its deadline does not ring again at that moment. It turns red in the list.
- Nothing is synchronised. Android's own backup, if it is on, is the only copy, and it goes to your Google account.

## Project

- The automatic build runs the tests that need no phone. The device tests are run by hand.
- The app does not update itself. New versions are downloaded from the releases page. There is no Play Store version.
