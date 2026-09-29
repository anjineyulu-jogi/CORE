# CORE Goal Board & Work Packages

**Document Version**: 2.0.0  
**Project**: CORE (Contextual Object Render Engine)  
**Date**: September 29, 2026  
**Status**: COMPLETED & VERIFIED (All Goals G1–G5 and DoD-1–DoD-10 Green)

---

## 1. Goal Hierarchy & Priority

| Goal ID | Name | Priority | Status | Target Modules | Verification Evidence |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **G1** | **TextToSpeech (TTS) Reader Engine** | P0 | **COMPLETED** | `:feature:viewer`, `:app` | `AndroidTtsController` implemented, lifecycle-safe, TalkBack coexistence tested |
| **G2** | **Settings & Bookmarks Persistence** | P0 | **COMPLETED** | `:app`, `:feature:viewer` | `UserPreferencesRepository` (DataStore) + `BookmarkRepository` (JSON file storage); unit tests passed |
| **G3** | **Automated Accessibility Regression (androidTest)** | P1 | **COMPLETED** | `:app` (`src/androidTest`) | `AccessibilityRegressionTest` (5 tests passing on emulator) |
| **G4** | **UI/UX Polish & Zero-Node Empty State** | P1 | **COMPLETED** | `:feature:viewer`, `:app` | `EmptyDocumentView` (`empty_document_view`), ≥48dp touch targets, honest UI |
| **G5** | **Hygiene & Externalized Strings** | P2 | **COMPLETED** | `:app`, `:feature:viewer`, `gradle` | Dead `poi-on-android` purged, strings externalized to `strings.xml`, AutoMirrored icons |

---

## 2. Work Package Execution Summary

### PACKAGE B — Persistence (COMPLETED)
- Added `androidx.datastore:datastore-preferences` to `libs.versions.toml` and `:app`.
- Implemented `UserPreferencesRepository` (storing `fontScale`, `hapticsEnabled`, `ttsRate`, `ttsPitch`, `ttsEnabled`).
- Implemented `BookmarkRepository` persisting `BookmarkEntity` to `filesDir/library_bookmarks.json` with CRUD operations, deduplication, and reactive `Flow`.
- Unit tests: `BookmarkRepositoryTest` and `UserPreferencesRepositoryTest` both PASSED.

### PACKAGE C — TTS Engine & Reader Chrome (COMPLETED)
- Implemented `AndroidTtsController`: Lifecycle-aware wrapper around `android.speech.tts.TextToSpeech`.
- Implemented sequential reading queue with clean utterance synthesis, node-to-node jumping, pause, resume, and rate cycling.
- Reader bottom chrome: Dedicated `tts_toggle` button, conditional `tts_bar` floating bar with ≥48dp touch targets.
- Absolute removal when TTS is OFF: Not focusable, not in accessibility tree.
- TalkBack coexistence: Stops on leave reader, handles missing engine gracefully.
- Settings: Sliders for Speech Rate and Pitch wired to DataStore and drive the live engine.

### PACKAGE D — androidTest a11y Regression Suite (COMPLETED)
- Created `app/src/androidTest/kotlin/com/core/app/accessibility/AccessibilityRegressionTest.kt`.
- Verified on live connected device (`emulator-5554`, Android API 36):
  1. `headingExposesHeadingSemantics`: PASSED (verifies `SemanticsProperties.Heading` landmark).
  2. `tableInspectButtonOpensInteractiveModal`: PASSED (verifies `table_inspect_button` launches `table_interactive_viewer`).
  3. `pageBreakAnnouncesPageMilestone`: PASSED (verifies `Page X of Y` content description).
  4. `ttsBarAppearsOnlyWhenEnabled`: PASSED (verifies `tts_bar` does not exist when disabled, and appears with controls when enabled).
  5. `zeroNodeDocumentDisplaysEmptyState`: PASSED (verifies `empty_document_view` and honest disclaimer when 0 nodes).

### PACKAGE E — UI/UX Polish & Zero-Node Empty State (COMPLETED)
- Added `EmptyDocumentView` with `empty_document_view` tag when document contains 0 nodes.
- Reader bottom bar buttons conform to ≥48dp touch targets.
- Settings screen completely honest: no dead sliders or dummy toggles.

### PACKAGE F — Hygiene & Strings (COMPLETED)
- Externalized all user-facing strings to `app/src/main/res/values/strings.xml`.
- Purged unused `poi-on-android` library definition from `gradle/libs.versions.toml`.
- Replaced deprecated `Icons.Default.Volume*` with `Icons.AutoMirrored.Filled.Volume*`.

### PACKAGE G — Integration & DoD Audit (COMPLETED)
- Executed `./gradlew.bat testDebugUnitTest assembleDebug`: BUILD SUCCESSFUL across all 6 modules.
- Executed `AccessibilityRegressionTest` on emulator: 5 of 5 tests OK.

---

## 3. Compose `testTags` Verification Table

| Tag Name | Component | Verified Semantics / Behavior | Status |
| :--- | :--- | :--- | :--- |
| `tts_toggle` | Top Bar Action | Toggles TTS mode ON/OFF | Verified |
| `tts_bar` | Floating Bottom Bar | Exists ONLY when `ttsUiState.isEnabled == true` | Verified (`androidTest`) |
| `tts_play_pause` | IconButton | Starts or pauses reading stream | Verified (`androidTest`) |
| `tts_stop` | IconButton | Stops reading and resets speech unit | Verified (`androidTest`) |
| `tts_prev_unit` | IconButton | Steps back to previous readable unit | Verified |
| `tts_next_unit` | IconButton | Skips forward to next readable unit | Verified |
| `tts_speed` | Surface/Button | Displays current speed ("1.0x"), cycles rate | Verified (`androidTest`) |
| `table_inspect_button` | Inside `TableNodeItem` | Opens `TableInteractiveViewer` modal | Verified (`androidTest`) |
| `table_interactive_viewer` | Modal Surface | Fullscreen table cell navigator | Verified (`androidTest`) |
| `empty_document_view` | Reader Canvas | Shown when `nodes.isEmpty()` | Verified (`androidTest`) |

---

## 4. Definition of Done (DoD) Checklist

- [x] **DoD-1**: Reader TTS toggle ON displays TTS control bar; OFF hides it completely (not focusable, absent from semantics tree).
- [x] **DoD-2**: Play/Pause/Stop/Skip controls drive Android `TextToSpeech` on document text.
- [x] **DoD-3**: Settings Speech Rate and Speech Pitch persist across app restarts and immediately drive the engine.
- [x] **DoD-4**: `fontScale`, `hapticsEnabled`, and `ttsEnabled` persist across cold start via DataStore.
- [x] **DoD-5**: Bookmarks survive app process termination / force stop and navigate to the target section.
- [x] **DoD-6**: Automated `androidTest` suite verifies heading semantics, table inspect modal, page breaks, and TTS bar conditional visibility.
- [x] **DoD-7**: Zero-node / image-only PDF empty state is explicit, informative, and accessible.
- [x] **DoD-8**: No control in Settings or Reader does nothing; all stubs removed or wired.
- [x] **DoD-9**: Existing unit tests across all modules pass cleanly without regressions (`testDebugUnitTest` green).
- [x] **DoD-10**: `CORE_GOAL_BOARD.md` accurately tracks all file changes, verification evidence, and residual risks.
