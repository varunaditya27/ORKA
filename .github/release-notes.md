**The language model is not in the APK.** ORKA works without it. To use it, copy it to the phone first:

1. Download [`gemma-4-E4B-it.litertlm`](https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm) to a computer.
2. Connect the phone with USB debugging on, and run:

   ```bash
   adb push gemma-4-E4B-it.litertlm /data/local/tmp/
   ```

3. Install the APK below: open it on the phone, or run `adb install -r orka-*.apk`.
4. Open ORKA. Settings should say **Offline AI: On**.

Updates install over the old version and keep your tasks. The model is copied only once. Needs Android 12 or later. The
full guide is in [`docs/RUNNING.md`](https://github.com/varunaditya27/ORKA/blob/main/docs/RUNNING.md).
