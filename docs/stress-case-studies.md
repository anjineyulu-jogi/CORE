# CORE stress and speech case studies

Evidence is from the API 36 emulator `emulator-5554` on 26 Oct 2026, debug build installed after the speech-queue and storage changes. These notes describe what that build actually did.

## Case 1: System speech used to stop between sections

Sample: `sample_accessible_guide.pdf`, speech rate 1x, before the queue change.

- 11-character section: speak at 1792990404301, finished at 1792990408816 (4515 ms).
- Next section was not spoken until 1792990409306, a 490 ms gap after `stop()`.
- A 48-character section then took 3774 ms, and a 64-character section took 5857 ms.

The gap came from flushing the Android speech engine at every section boundary. The engine's own speaking time was the larger cost.

## Case 2: System speech now keeps the next section queued

Same guide, after the queue change. Log tag `CORE_A11Y_DBG`.

- 10:31:29.069 unit 0 flushed (11 characters).
- 10:31:29.074 unit 1 added, 5 ms later.
- 10:31:32.664 unit 2 added when unit 0 finished. No "stop before next unit" line.

Longer sample `sample_college_paper.docx`:

- 10:44:27.799 unit 0 flushed (56 characters).
- 10:44:27.805 unit 1 added.
- 10:44:34.561 unit 2 added, 3 ms after unit 0 completed.
- 10:44:40.893 unit 3 added, 2 ms after the next completion.
- Completions at 10:44:44.274 and 10:44:49.978 did not queue another section because the paper only has four spoken sections.

Autoplay no longer calls `stop()` between sections. A skipped section still stops, so the old section does not keep playing.

## Case 3: Installing Piper crashed startup

The debug APK contains `libsherpa-onnx-jni.so` for `arm64-v8a` and `armeabi-v7a` only. This emulator reports `ro.product.cpu.abi=x86_64`.

After the Piper Lessac files were copied into `files/tts_models/piper-en-lessac`, the next launch died:

- pid 12468, thread `DefaultDispatch`
- `Fatal signal 11 (SIGSEGV)` in `libsherpa-onnx-jni.so` while the linker ran the library constructors
- the stack goes through `native_bridge` and `/system/lib64/arm64/libc.so`
- ActivityManager then force-finished `com.core.app/.MainActivity`

The neural controller was loading that library from its constructor whenever the model files existed, including when speech was still on the Android system voice. That load is no longer done at construction. Thread-count and end-of-section drain edits were put back, because synthesis never ran far enough to time them.

Relaunch with the same model files left process 12650 alive on the testing-features dialog, and logcat had no new `SIGSEGV`. Selecting Piper logged `skip neural load on x86 translator` for `piper-en-lessac` and the same process stayed alive. Neural speech still cannot be timed on this emulator.

Long sections used to be merged into one audio buffer before playback could start. `NeuralChunkQueue` now publishes each synthesized piece immediately. `testChunkQueueReleasesFirstAudioBeforeSynthesisFinishes` shows the first piece can be taken while synthesis is still incomplete.

## Case 4: Storage access was broader than document opening needs

The debug APK before this pass could request all-files access and could read a raw `file://` path. Documents already copy through the content resolver into `files/library_docs`.

The installed debug APK now reports:

- `android:allowBackup` = false
- no `MANAGE_EXTERNAL_STORAGE`
- `READ_EXTERNAL_STORAGE` only through API 32
- `WRITE_EXTERNAL_STORAGE` only through API 29
- view filters use `content`, not `file`

Direct file reads from an incoming URI are limited to the app's own files and cache directories.

## Case 5: Navigation stress, rotation, and low memory

After opening `sample_financial_report.csv`:

- Monkey seed 1793219131979, 250 events, 60 ms throttle, package `com.core.app` only. Finished in 17806 ms. Dropped 1 key. No crash line.
- Display rotation was set to landscape and back to portrait.
- `am send-trim-memory com.core.app RUNNING_CRITICAL` ran.
- `sample_multi_sheet_workbook.xlsx` was delivered to the running activity.

Process 11917 was still alive afterward. Logcat had no `FATAL EXCEPTION` for that window.

## Case 6: The page line was its own slow utterance, and Piper selection turned speech back off

After the queue change, the sample guide still started with an 11-character "Page 1 of 1" utterance. That line took about 2 seconds before the heading. The reader now joins a leading page announcement onto the next section.

Verified on process 14533, 26 Oct 2026, 11:53:

- `system speak unit=0 chars=61 queue=FLUSH`
- `system speak unit=1 chars=64 queue=ADD` at 12 ms later

The saved engine was Piper. On this x86_64 emulator the neural library is skipped. Before the follow-up, the speech button could report "Speech enabled" while the player stayed off, because the UI kept the failed neural state and the saved speech preference was still off. After the change, the same process logged `setEnabled request=true` with `ui=true`, then `fallback system keep=SYSTEM enabled=true`, and the control read "Turn speech off" with the play bar present.

Neural synthesis time is still unmeasured. The library did not run.

## Case 7: The first Piper section was a one-time cost

A later debug build included `lib/x86_64/libsherpa-onnx-jni.so`. The loader reported that library from the APK, and Piper Lessac initialized without a `SIGSEGV`. Process 15375, then 15680, stayed alive. Release builds still ship only `arm64-v8a` and `armeabi-v7a`.

Sample guide, rate 1x, 22050 Hz. Log tag `CORE_A11Y_DBG`.

No warmup, process 15083:

- 61 characters, 84008 samples, synth 10372 ms, audio 3809 ms.
- Next 64 characters, synth 3182 ms, audio 3761 ms.

Warmup text "Ready." took 3469 ms on process 15375. The first real section was still slow:

- 61 characters, 85816 samples, synth 9692 ms, audio 3891 ms.
- Next 64 characters, synth 2982 ms, audio 4005 ms.

A four-word warmup does not pay the cost of the first full section. That warmup was removed.

Warmup text "This is a short sentence used to prepare the voice before reading." took 8363 ms on process 15680 at 12:29:19. The samples are discarded. The next user section, at 12:29:46:

- 61 characters, 82573 samples, synth 3874 ms, audio 3744 ms.

The first spoken section is now about as long as its audio. The slow generate runs while the voice is loading, before speech is marked available.

## Case 8: Later Monkey runs stalled in the emulator, and the sample documents did not

On 26 Oct 2026 the installed debug build was versionCode 21, with the Piper warmup present. Only `piper-en-lessac` was on the device. Kokoro was not installed, so it was not timed.

Monkey seed `1793120456294` stopped at event 94 of 250. Seed `1793029908585` stopped at event 29 of 200. Both said the system had crashed after `dumpsys meminfo` timed out at 10 seconds. CORE was still alive afterward: process 20269, then process 20617. The crash buffer had no `FATAL EXCEPTION` for the app. Google’s speech service was still resident, about 265 MB, while CORE was about 278 MB.

A sweep that does not ask Monkey to dump process memory then opened, in one process:

- `sample_accessible_guide.pdf`
- `sample_financial_report.csv`
- `sample_college_paper.docx`
- `sample_multi_sheet_workbook.xlsx`

Each open scrolled once. The display rotated to landscape and back. `RUNNING_CRITICAL` was sent. Process 20860 was still alive, and the crash buffer was empty. `onNewIntent` loads a new `asset` extra, so the later files were delivered to the already running activity.

## Case 9: Kokoro stays slower than its audio on this emulator

Kokoro was copied into `files/tts_models/kokoro-multi` and selected. The emulator has 6 CPUs. Rate 1x, 24000 Hz. Log tag `CORE_A11Y_DBG`.

With the Chinese lexicon and dictionary included, two threads, process 21359:

- Warmup 20152 ms.
- 61 characters, synth 19872 ms, audio 4670 ms.
- Next 64 characters, synth 16432 ms, audio 4118 ms.
- ActivityManager reported `ANR in com.core.app` at 16:36:33 while the voice was still loading. The process stayed alive.

Four threads, process 21791, same full lexicon:

- Warmup 14715 ms.
- 61 characters, synth 20918 ms, audio 4666 ms.
- Next 64 characters, synth 17834 ms, audio 4115 ms.

More threads made loading faster and the spoken sections slower, so Kokoro stays on two threads.

English only (`lexicon-us-en.txt`, no Chinese dictionary), two threads, process 22174:

- Warmup 10928 ms.
- 61 characters, synth 16867 ms, audio 4670 ms.
- Next 64 characters, synth 10830 ms, audio 4118 ms.

That configuration is the one kept. Kokoro on this x86_64 emulator is still about 2.6 to 3.6 times slower than the audio it produces. Piper, after its sentence warmup, was about as long as its audio.
