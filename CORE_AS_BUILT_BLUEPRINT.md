# CORE (Contextual Object Render Engine): Comprehensive As-Built Blueprint

**Document Version**: 1.0.0 (As-Built)  
**Date**: September 28, 2026  
**Target Codebase**: `com.core.app` / `com.core.viewer` / `com.core.parser`  
**Platform**: Android (Kotlin 2.3.0, Jetpack Compose, Material 3, Android 15 / API 35)  
**Operating Mode**: Architecture & Implementation Audit (Zero Code Modifications)

---

## 1. Executive Summary: One-Page "CORE Today"

### 1.1 Product Purpose & Identity
CORE (**Contextual Object Render Engine**) is an accessibility-first Android document reader engineered specifically for blind, low-vision, and assistive-technology-reliant users. Rather than treating documents as visual page canvases or dumping flat, unstructured plain text, CORE ingests structured document binaries (`.docx` and `.pdf`), parses their internal object hierarchies into a unified semantic node tree (`DocumentNode`), and maps that hierarchy 1:1 into Android's Jetpack Compose Accessibility/Semantics tree.

### 1.2 What Works Today (Production-Ready)
1. **Zero-Cloud Local Ingestion**: 100% offline, privacy-first parsing for `.docx` (via native OpenXML DOM streaming) and vector `.pdf` (via PDFBox-Android with custom spatial layout analysis).
2. **TalkBack Structural Navigation**: Headings are registered as true accessibility headings (`semantics { heading() }`), enabling screen reader granularity gestures (jump by heading).
3. **Interactive Table Inspection Mode**: Complex 2D tables are rendered in a dedicated cell inspector (`TableInteractiveViewer`) announcing exact coordinates (`Row X of Y, Column A of B`), headers, and row/column span descriptors with directional navigation buttons.
4. **Active Reading Navigation**: Fast scroll scrubber with live "Page X of Y" bubble, "Go to Page" modal dialog, dynamic pagination (physical pages for PDF, virtual 16-node pages for DOCX), and Table of Contents (TOC) drawer.
5. **Persistent Library & Sandbox Caching**: File picker imports are copied to application-sandboxed storage (`filesDir/library_docs/`) and indexed in `library_history.json` with deduplication and metadata.
6. **Diagnostics & Bug Reporting**: Uncaught crash hook (`GlobalCrashHandler`) and in-app modal (`BugReportDialog`) dispatch structured diagnostics to Firebase Firestore via pure REST (`HttpURLConnection`), backed by local fallback queuing without heavy Google Play Services SDKs.

### 1.3 Critical Architectural Limitations & Stubs
1. **TTS Sliders Are Unwired Stubs**: The Settings screen provides "Speech Rate" and "Speech Pitch" sliders, but **no Android `TextToSpeech` engine is integrated into the reader**. CORE relies entirely on the system TalkBack screen reader for audio output.
2. **Bookmarks Are In-Memory Only**: Bookmarks saved during reading are held in a `MutableStateFlow` in `DocumentViewerViewModel`; they are **not persisted** to disk or database and vanish on process termination.
3. **Settings Are Not Persisted**: Font scale, haptic toggles, and TTS slider values reside solely in Compose state in `AppNavigationShell`—restarting the app resets them to defaults.
4. **No Scanned PDF / OCR Engine**: Scanned or image-only PDFs with no embedded glyph vectors yield zero text nodes. While the `PdfPageExtractor` interface was designed for OCR extensibility, only `PdfBoxPageExtractor` is implemented.
5. **Zero Localization (Hardcoded English)**: Android `strings.xml` defines only `app_name`. All headings, accessibility labels, dialog texts, and button strings are hardcoded English literals.
6. **No Automated UI / TalkBack Instrumentation Tests**: 100% of automated tests are local JVM unit tests (`src/test/kotlin`). Zero Compose UI or accessibility regression tests exist in `androidTest`.

---

## 2. System & Repository Map

### 2.1 Multi-Module Architecture
The project is modularized into 5 Gradle subprojects, separating domain models, parser contracts, parser engines, and UI layers:

```
CORE (Root)
│
├── core:model               (Pure Kotlin data classes & node definitions)
├── core:parser-api          (Parser contracts, registry, and custom exceptions)
│
├── feature:parser-docx      (OpenXML DOM docx parsing engine)
├── feature:parser-pdf       (PDFBox-Android vector & spatial layout parser)
├── feature:viewer          (Compose reader screen, scrubber, TOC, table viewer)
│
└── app                      (Application shell, navigation, history, settings, crash reporting)
```

```mermaid
graph TD
    subgraph "Application Layer"
        APP[":app"]
    end

    subgraph "Feature Modules"
        VIEWER[":feature:viewer"]
        PARSER_DOCX[":feature:parser-docx"]
        PARSER_PDF[":feature:parser-pdf"]
    end

    subgraph "Core Domain Layer"
        PARSER_API[":core:parser-api"]
        MODEL[":core:model"]
    end

    APP --> VIEWER
    APP --> PARSER_DOCX
    APP --> PARSER_PDF
    APP --> PARSER_API
    APP --> MODEL

    VIEWER --> MODEL
    VIEWER --> PARSER_API

    PARSER_DOCX --> PARSER_API
    PARSER_DOCX --> MODEL

    PARSER_PDF --> PARSER_API
    PARSER_PDF --> MODEL

    PARSER_API --> MODEL
```

### 2.2 Gradle, Android Gradle Plugin (AGP), and Kotlin Configuration
- **Android Gradle Plugin**: `8.13.2`
- **Gradle Wrapper**: `8.11.1` (`gradle/wrapper/gradle-wrapper.properties`)
- **Kotlin Version**: `2.3.0` (with Compose Compiler Gradle Plugin `org.jetbrains.kotlin.plugin.compose`)
- **Java Compatibility**: `JavaVersion.VERSION_21` (Target & Source compatibility across all modules)
- **Kotlin JVM Toolchain**: `21`
- **Build Configurations**:
  - `minSdk = 26` (Android 8.0 Oreo)
  - `targetSdk = 35` (Android 15 Vanilla Ice Cream)
  - `compileSdk = 35`
  - `versionCode = 1`
  - `versionName = "1.0.0"`
  - `namespace = "com.core.app"` (and respective module namespaces)

### 2.3 Dependency Inventory & Version Catalog Analysis
From `gradle/libs.versions.toml`:

| Library / Artifact | Version | Usage & Location | Status |
| :--- | :--- | :--- | :--- |
| `androidx.compose.bom` | `2024.12.01` | BOM for Compose runtime, UI, graphics, tooling | **Active & Central** |
| `androidx.compose.material3:material3` | (from BOM) | Full Material 3 theming, Navigation, Dialogs, Cards | **Active** |
| `androidx.navigation:navigation-compose` | `2.8.5` | Defined in version catalog | **Dead Code / Unused** (Navigation is implemented via custom `AppNavigationShell` state machine) |
| `androidx.activity:activity-compose` | `1.9.3` | Single-activity back handling, `rememberLauncherForActivityResult` | **Active** |
| `androidx.lifecycle:lifecycle-viewmodel-compose` | `2.8.7` | `viewModel()` lifecycle injection | **Active** |
| `org.jetbrains.kotlinx:kotlinx-coroutines-android` | `1.10.1` | Background parsing, disk I/O, network crash upload | **Active** |
| `com.tom-roush:pdfbox-android` | `2.0.27.0` | In `feature:parser-pdf`: glyph extraction, font metrics, CMap | **Active** |
| `org.apache.poi:poi-ooxml` (`poi-on-android`) | `3.17` | Declared in `libs.versions.toml` | **Dead Config / Not Linked** (DOCX is parsed natively without POI) |
| `junit:junit` | `4.13.2` | Local unit test runner across all modules | **Active** |
| `org.jetbrains.kotlinx:kotlinx-coroutines-test` | `1.10.1` | Testing coroutines and ViewModel StateFlows | **Active** |
| `io.mockk:mockk` | `1.13.13` | Mocking in unit tests | **Active** |
| `org.robolectric:robolectric` | `4.14.1` | Android framework simulation in local JVM tests | **Active** |

---

## 3. Product Surface & User Flows

### 3.1 Screen Inventory

1. **Home Screen (`HomeScreen.kt`)**:
   - **Role**: Onboarding, quick open, and direct access to built-in sample document.
   - **Key Elements**:
     - Large Hero card introducing CORE's accessibility mission.
     - "Open Document" prominent action button (`Icons.Default.FileOpen`).
     - "Quick Sample: College Research Paper" card loading `sample_college_paper.pdf` from assets.
     - "Recent Documents" preview section (showing top 3 recently opened files with timestamps).
     - Informational "Accessibility Features" card outlining heading navigation, table inspection, and offline safety.

2. **Library Screen (`LibraryScreen.kt`)**:
   - **Role**: Document management, history, and search.
   - **Key Elements**:
     - Search filter bar (`OutlinedTextField`) filtering loaded records by document name in real-time.
     - LazyColumn displaying document cards with file type badge (`PDF` or `DOCX`), formatted file size (`KB`/`MB`), and relative last-opened timestamp (`Just now`, `X hours ago`, `X days ago`).
     - "Remove" action per card with automatic disk cleanup of cached sandbox copies.
     - "Open Another File" floating action button.

3. **Document Reader Screen (`DocumentViewerScreen.kt`)**:
   - **Role**: Primary reading canvas.
   - **Key Elements**:
     - `ModalNavigationDrawer` housing `TableOfContentsDrawer` (lists all document Headings with level indentation and direct scroll jumps).
     - `TopAppBar` with TOC drawer toggle, document title, in-document search toggle, bookmark toggle (`Bookmark` / `BookmarkBorder`), and font scale bottom sheet trigger (`FormatSize`).
     - `SearchTopBar`: In-place text query input with hit counter ("Match X of Y"), Next/Previous match navigation buttons, and query clearing.
     - `LazyColumn` reading feed rendering typed node composables with `PageBreakItem` dividers.
     - `FastScrollScrubber`: Right-aligned draggable vertical scrubber with live floating `Page X of Y` pill indicator.
     - `DocumentNavigationBar`: Bottom docked bar with `Previous Page`, `Next Page`, and interactive `Page X of Y` badge button.
     - `GoToPageDialog`: Modal popup with direct numeric page selection slider and confirmation button.
     - `TableInteractiveViewer`: Full-screen accessible modal inspection mode for tabular data.
     - `FontScaleBottomSheet`: Modal bottom sheet with 80% to 180% text zoom slider.

4. **Bookmarks Screen (`BookmarksScreen.kt`)**:
   - **Role**: Centralized index of saved reading locations.
   - **Key Elements**:
     - Empty state with guidance on saving bookmarks.
     - List of saved bookmark cards with document title, 1-based node position ("Node #15"), snippet excerpt, "Remove" button, and "Jump to Section" button.

5. **Settings Screen (`SettingsScreen.kt`)**:
   - **Role**: User preferences and engine information.
   - **Key Elements**:
     - Visual Accessibility: Text Zoom/Scale slider (80% - 180%).
     - Tactile Feedback: Boundary Haptics switch (vibrations for tables and H1 headings).
     - Speech & Audio (TTS): Speech Rate (0.75x - 2.0x) and Speech Pitch (0.8x - 1.5x) sliders (*Note: Stubs*).
     - Screen Reader Tips: Card summarizing 1:1 TalkBack gestures and table coordinates.
     - Diagnostics: "Report a Bug / Send Feedback" button.
     - Engine Architecture & License: Proprietary copyright notice and version info.

6. **About Us Dialog (`AboutUsDialog.kt`)**:
   - **Role**: Educational modal accessible from app drawer.
   - **Key Elements**: CORE mission statement and comparison cards detailing structural reading vs flat OCR, interactive tables, hierarchical outlines, and 100% offline privacy.

7. **Bug Report Dialog (`BugReportDialog.kt`)**:
   - **Role**: Diagnostic feedback modal accessible from Settings or navigation drawer.
   - **Key Elements**: Issue description input, optional user email/contact input, support contact details (`support@coreaccessible.org`), and direct asynchronous dispatch to Firebase Firestore.

### 3.2 Navigation Architecture & State Machine

CORE does **not** use Jetpack Navigation Compose graphs (`NavHost`). Instead, it implements a lightweight, predictable state machine in `AppNavigationShell.kt` using an `enum class AppTab`:

```mermaid
stateDiagram-v2
    [*] --> HOME

    HOME --> READER: Open File / Sample / Recent
    HOME --> LIBRARY: Bottom Tab Click
    HOME --> BOOKMARKS: Bottom Tab Click

    LIBRARY --> READER: Tap Stored Document
    LIBRARY --> HOME: Bottom Tab Click
    LIBRARY --> BOOKMARKS: Bottom Tab Click

    BOOKMARKS --> READER: Tap Bookmark "Jump to Section"
    BOOKMARKS --> HOME: Bottom Tab Click
    BOOKMARKS --> LIBRARY: Bottom Tab Click

    READER --> HOME: Bottom Tab Click
    READER --> LIBRARY: Bottom Tab Click
    READER --> BOOKMARKS: Bottom Tab Click

    state "Modal Drawers & Dialogs" as Modals {
        DRAWER: App Navigation Drawer
        SETTINGS: Settings Screen (AppTab.SETTINGS)
        ABOUT: About Us Dialog
        BUG: Bug Report Dialog
        FONT: Font Scale Bottom Sheet
        GOTO: Go To Page Dialog
        INSPECT: Table Interactive Viewer
    }
```

### 3.3 Permissions, Offline Boundaries, and SAF Reality
- **Android Manifest Permissions**:
  ```xml
  <uses-permission android:name="android.permission.INTERNET" />
  <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
  ```
- **Storage Access Framework (SAF)**:
  - File selection uses `ActivityResultContracts.OpenDocument()` with MIME types `application/pdf` and `application/vnd.openxmlformats-officedocument.wordprocessingml.document`.
  - Zero runtime storage permissions requested (`READ_EXTERNAL_STORAGE` / `MANAGE_EXTERNAL_STORAGE` are **not requested or needed**).
  - Selected files are copied via `ContentResolver.openInputStream(uri)` directly into the private app sandbox: `context.filesDir/library_docs/doc_{safeBase}_{hash}{ext}`.
- **Offline Integrity**:
  - All document parsing (PDF and DOCX) executes 100% locally on the device CPU.
  - Zero document data, text, or metadata is ever transmitted over the network.
  - The `INTERNET` permission is utilized solely for Firebase Firestore crash/bug reporting. If offline, reports are safely queued to disk (`filesDir/crash_reports/`).

---

## 4. Information Architecture & State Management

### 4.1 Data Models (`core:model`)

#### `DocumentNode` Hierarchy
The fundamental unit of document representation is a sealed class in `core/model/src/main/kotlin/com/core/model/DocumentNode.kt`:

```kotlin
sealed class DocumentNode {
    abstract val readingOrder: Int

    data class Paragraph(
        override val readingOrder: Int,
        val text: String,
        val spans: List<InlineSpan> = emptyList()
    ) : DocumentNode()

    data class Heading(
        override val readingOrder: Int,
        val text: String,
        val level: Int, // 1 to 6
        val spans: List<InlineSpan> = emptyList()
    ) : DocumentNode()

    data class ListItem(
        override val readingOrder: Int,
        val text: String,
        val isOrdered: Boolean = false,
        val level: Int = 0,
        val itemIndex: Int = 1,
        val spans: List<InlineSpan> = emptyList()
    ) : DocumentNode()

    data class Link(
        override val readingOrder: Int,
        val text: String,
        val url: String
    ) : DocumentNode()

    data class Image(
        override val readingOrder: Int,
        val contentDescription: String,
        val caption: String? = null,
        val imageUri: String? = null,
        val imageBytes: ByteArray? = null
    ) : DocumentNode()

    data class Table(
        override val readingOrder: Int,
        val rows: List<TableRow>
    ) : DocumentNode()

    data class PageBreak(
        override val readingOrder: Int,
        val pageNumber: Int,
        val totalPages: Int = 1
    ) : DocumentNode()
}
```

#### Supporting Models
- `InlineSpan(start: Int, end: Int, type: SpanType)`: Formatting ranges for `BOLD`, `ITALIC`, `UNDERLINE`, and `STRIKETHROUGH`.
- `TableRow(cells: List<TableCell>)`
- `TableCell(text: String, isHeader: Boolean, colSpan: Int, rowSpan: Int)`
- `DocumentMeta(name: String, mimeType: String, sizeBytes: Long)`: Helper properties `isPdf` and `isDocx`.

### 4.2 Reader State & ViewModels

#### `DocumentViewerViewModel` (`feature:viewer`)
- **State Container**: Exposes `uiState: StateFlow<DocumentUiState>`.
- **`DocumentUiState`**:
  ```kotlin
  data class DocumentUiState(
      val isLoading: Boolean = false,
      val documentMeta: DocumentMeta? = null,
      val nodes: List<DocumentNode> = emptyList(),
      val errorMessage: String? = null,
      val currentReadingIndex: Int = 0,
      val fontScale: Float = 1.0f,
      val searchQuery: String = "",
      val searchMatches: List<Int> = emptyList(),
      val activeSearchMatchIndex: Int = -1,
      val isInspectTableOpen: Boolean = false,
      val activeTableNode: DocumentNode.Table? = null
  )
  ```
- **Virtual Pagination Logic**:
  - `pageIndices: List<Int>`: Precomputed list of node indices representing page boundaries.
  - For PDF: Derived from `DocumentNode.PageBreak` positions inserted directly by `PdfDocumentParser`.
  - For DOCX: Since DOCX flows as a continuous stream of XML elements, `DocumentViewerViewModel` dynamically synthesizes virtual pages every **16 content nodes** (or at explicit `DocumentNode.PageBreak` instances), ensuring consistent page-stepping navigation across both formats.
- **Bookmarks**:
  - Held in `_bookmarks: MutableStateFlow<List<BookmarkItem>>`.
  - `BookmarkItem(id: String, documentName: String, nodeIndex: Int, snippet: String, timestamp: Long)`.
  - **Reality**: Stored purely in RAM. Lost upon app exit or process death.

### 4.3 Persistence Architecture

```mermaid
graph LR
    subgraph "Android Private FilesDir (context.filesDir)"
        HIST["library_history.json<br/>(JSONArray of DocumentRecords)"]
        DOCS["library_docs/<br/>doc_{safeBase}_{hash}.ext"]
        CRASH["crash_reports/<br/>crash_{uuid}.json"]
    end

    subgraph "In-Memory State (RAM Only)"
        BM["DocumentViewerViewModel._bookmarks<br/>(Lost on Kill)"]
        SET["AppNavigationShell State<br/>(fontScale, haptics, tts)"]
    end

    SAF[SAF ContentResolver] -->|Copy Stream| DOCS
    REPO[DocumentHistoryRepository] -->|JSON Read/Write| HIST
    CRASH_REP[FirebaseCrashReporter] -->|Write/Delete| CRASH
```

1. **`DocumentHistoryRepository` (`app/src/main/kotlin/com/core/app/data/DocumentHistoryRepository.kt`)**:
   - Manages `library_history.json` directly via `org.json.JSONArray` and `org.json.JSONObject`.
   - Threading: Dispatches writes via `withContext(Dispatchers.IO)`.
   - Deduplication: Matches records by file URI, local cached path, or matching display name and file size.
   - Deletion: Calling `removeRecord(id)` deletes the entry from JSON and immediately invokes `.delete()` on the cached sandbox file.

---

## 5. Reader Engine Deep Dive

```mermaid
sequenceDiagram
    autonumber
    actor User
    participant Shell as AppNavigationShell
    participant VM as DocumentViewerViewModel
    participant Reg as DocumentParserRegistry
    participant Engine as Docx / Pdf Parser
    participant UI as DocumentViewerScreen

    User->>Shell: Select File (SAF)
    Shell->>Shell: Copy to sandbox cache
    Shell->>VM: loadDocument(file, meta)
    VM->>VM: Set uiState.isLoading = true
    VM->>Reg: getParser(meta.mimeType)
    Reg->>Engine: parse(inputStream, meta)
    Engine-->>VM: Flow<DocumentNode>
    VM->>VM: Compute pageIndices & search matches
    VM-->>UI: uiState.nodes (Ready)
    UI->>User: Render LazyColumn + Semantics
```

### 5.1 DOCX Ingestion Engine (`feature:parser-docx`)
- **Class**: `DocxDocumentParser`
- **Mechanism**:
  - Opens `InputStream` as `java.util.zip.ZipInputStream`.
  - Locates `word/document.xml`.
  - Extracts embedded raster images directly from `word/media/*` zip entries into memory byte arrays.
  - Builds DOM via `DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(input)`.
- **Node Reconstruction**:
  - Headings & Paragraphs: Inspects `<w:pStyle w:val="Heading1">` through `Heading6`. Maps to `DocumentNode.Heading(level = 1..6)`. Otherwise parses as `DocumentNode.Paragraph`.
  - Inline Spans: Iterates `<w:r>` runs; inspects `<w:b/>`, `<w:i/>`, `<w:u/>`, `<w:strike/>`.
  - Lists: Inspects `<w:numPr>` for bullet and ordered list items.
  - Hyperlinks: Traverses `<w:hyperlink>` and matches relationship IDs against `word/_rels/document.xml.rels`.
  - Tables: Iterates `<w:tbl>`, `<w:tr>`, `<w:tc>`. Reads `<w:gridSpan w:val="N">` for horizontal `colSpan`.
  - Embedded Images: Parses `<w:drawing>` and `<a:blip r:embed="rIdX">`, matches against relationships, extracts raw bytes, and attaches to `DocumentNode.Image`.

### 5.2 PDF Ingestion & Spatial Layout Engine (`feature:parser-pdf`)
- **Classes**: `PdfDocumentParser`, `PdfBoxPageExtractor`, `SpatialLayoutSegmenter`
- **Mechanism**:
  - `PdfBoxPageExtractor` initializes `PDFBoxResourceLoader.init(context)` and loads `PDDocument.load(inputStream)`.
  - Extracted per physical page using a subclassed `PDFTextStripper` that intercepts `processTextPosition(TextPosition)`.
  - Captures exact vector bounding boxes: `(x, y, width, height, fontSize, fontName)`.
- **Spatial Segmentation Algorithm (`SpatialLayoutSegmenter.kt`)**:
  - Academic Paper / Two-Column Detection: Computes horizontal projection profiles across glyphs. If a prominent vertical gutter divides the page, text is segmented into Column 1 then Column 2, eliminating the classic "cross-column sentence scrambling" error common in standard PDF text extractors.
  - Table Reconstruction: Clusters aligned text bounding boxes across vertical and horizontal bounds. Automatically identifies grid structures, cell wrapping, and header rows (`isHeader = true`).
  - Headings: Identified by statistical font size thresholds relative to the median body text size on the page.

---

## 6. Accessibility Implementation (The Core Differentiator)

### 6.1 Semantic Tree Construction
Every node composable in `feature:viewer:ui:nodes` is explicitly configured with Jetpack Compose accessibility semantics:

| Document Node | Composable | Semantics Configuration | TalkBack Behavior |
| :--- | :--- | :--- | :--- |
| `DocumentNode.Heading` | `HeadingNodeItem.kt` | `semantics { heading() }` | Registered as native landmark. User can swipe down in TalkBack with granularity set to "Headings" to navigate between sections. |
| `DocumentNode.Paragraph` | `ParagraphNodeItem.kt` | Standard text semantics with inline URL clickability via `SearchHighlight.kt` | Continuous speech stream; regex-detected URLs are rendered as interactive links. |
| `DocumentNode.ListItem` | `ListNodeItem.kt` | `semantics { contentDescription = "Item $index of $total: $text" }` | Explicitly states list hierarchy and item position, preventing ambiguity in nested bullet points. |
| `DocumentNode.Link` | `LinkNodeItem.kt` | `Modifier.clickable` with `contentDescription = "Link: $text, opens $url"` | Tapping triggers `LocalUriHandler.current.openUri(url)`. |
| `DocumentNode.Image` | `ImageNodeItem.kt` | `semantics(mergeDescendants = true) { contentDescription = node.contentDescription }` | Reads clean descriptive alt-text; prevents reading raw internal image identifiers. |
| `DocumentNode.Table` | `TableNodeItem.kt` | `semantics { collectionInfo = ... }` | Announces "Table with X rows and Y columns. Tap Inspect Cells for detailed navigation." |
| `DocumentNode.PageBreak` | `PageBreakItem.kt` | `semantics { contentDescription = "Page $pageNumber of $totalPages" }` | Informs screen reader user when crossing physical page boundaries. |

### 6.2 Table Interactive Viewer (`TableInteractiveViewer.kt`)
Standard screen readers struggle with tables, frequently reading rows as run-on sentences. CORE solves this with a dedicated modal inspection mode:

```mermaid
graph TD
    subgraph "TableInteractiveViewer Modal Canvas"
        HEADER["Active Cell Coordinate Display<br/>'Row 2 of 10, Column 3 of 4'"]
        DESCR["Cell Header Context Announcement<br/>'Column: Price | Row: Item 2'"]
        CONTENT["Cell Value Display (Scaled Text)"]
        
        subgraph "Directional Tactile D-Pad"
            UP["▲ Up Cell"]
            DOWN["▼ Down Cell"]
            LEFT["◀ Left Cell"]
            RIGHT["▶ Right Cell"]
        end
    end

    HEADER --> DESCR --> CONTENT
    LEFT -.->|Haptic Click| CONTENT
    RIGHT -.->|Haptic Click| CONTENT
    UP -.->|Haptic Click| CONTENT
    DOWN -.->|Haptic Click| CONTENT
```

- **Coordinates**: TalkBack explicitly announces `Row X of Y, Column A of B`.
- **Header Memory**: If a cell is inside a table with headers, TalkBack announces the associated column header before speaking the cell data.
- **Span Awareness**: Handles merged cells (`colSpan > 1`, `rowSpan > 1`) and announces span scope.
- **Haptics**: Triggers `HapticFeedbackType.TextHandleMove` on each cell movement; vibrates with `HapticFeedbackType.LongPress` when reaching table boundaries.

---

## 7. Settings & Customization Inventory

| Setting Name | Category | UI Control | Implementation Reality | Persistence |
| :--- | :--- | :--- | :--- | :--- |
| **Text Zoom / Scale** | Visual | Slider (`0.8f` to `1.8f`, 9 steps) | **Active & Functional**: Directly scales typography across all node composables and table cells. | **None (RAM Only)**: Held in Compose state; lost on restart. |
| **Boundary Haptics** | Tactile | Switch (Toggle) | **Active & Functional**: Triggers haptic feedback when entering tables and passing H1 headings. | **None (RAM Only)**: Held in Compose state; lost on restart. |
| **Speech Rate** | Audio (TTS) | Slider (`0.75f` to `2.0f`, 5 steps) | **STUB / UNWIRED**: Changes slider UI state; **no TTS engine is hooked**. | **None (RAM Only)** |
| **Speech Pitch** | Audio (TTS) | Slider (`0.8f` to `1.5f`, 7 steps) | **STUB / UNWIRED**: Changes slider UI state; **no TTS engine is hooked**. | **None (RAM Only)** |
| **Report a Bug** | Diagnostics | OutlinedButton | **Active & Functional**: Opens `BugReportDialog`, builds `CrashReport`, and posts to Firebase Firestore. | N/A (Action) |
| **License / Engine Info** | General | Card | **Static**: Displays proprietary copyright notice and version string. | N/A (Static) |

---

## 8. Diagnostics, Bug Reporting & Telemetry

### 8.1 Architecture & Pipeline
CORE features a complete, zero-dependency diagnostics infrastructure that operates without the heavy Google Play Services Firebase SDK:

```mermaid
graph TD
    CRASH[Uncaught Exception on Any Thread] --> GCH[GlobalCrashHandler]
    MANUAL[User 'Report a Bug' Dialog] --> BRD[BugReportDialog]

    GCH --> FCR[FirebaseCrashReporter.createReport]
    BRD --> FCR

    FCR --> DISK["Save to Disk Queue<br/>filesDir/crash_reports/crash_{id}.json"]
    
    GCH --> SYNC[uploadReportSynchronous 2.5s Timeout]
    BRD --> ASYNC[uploadReportToFirebase Coroutine]

    SYNC --> REST[Firestore REST API]
    ASYNC --> REST
    
    APP_BOOT[CoreApplication Boot] --> BOOT_SYNC[FirebaseCrashReporter.uploadPendingReports]
    BOOT_SYNC --> REST
    BOOT_SYNC -->|On Success| DELETE_FILE[Delete Local JSON File]
```

### 8.2 Diagnostics Data Schema (`CrashReport.kt`)
The JSON payload dispatched to Firestore (`projects/core-reader-app-2026/databases/(default)/documents/crash_reports` or `bug_reports`) captures:
- `id`: Unique UUID.
- `timestamp` & `timestampIso`: UTC ISO-8601 timestamp.
- `exceptionType` & `message`: Canonical class name and error message.
- `stackTrace`: Truncated to 4,000 characters.
- `rootCause`: Resolved recursive cause string (up to 1,000 characters).
- `appVersionName` ("1.0.0") & `appVersionCode` (1).
- `deviceModel` (`Build.MODEL`) & `deviceManufacturer` (`Build.MANUFACTURER`).
- `androidSdkInt` (`Build.VERSION.SDK_INT`) & `androidRelease` (`Build.VERSION.RELEASE`).
- `availableRamBytes`, `totalRamBytes`, and `isLowMemory` (`ActivityManager.MemoryInfo`).
- `threadName` & `screenContext`.
- `isManualReport`, `userNotes`, and `userContact` (optional email).

---

## 9. Testing & Quality Assurance Status

### 9.1 Test Suite Inventory
All tests are JVM-based unit tests located under `src/test/kotlin/`:

| Module | Test Class | Tested Functionality |
| :--- | :--- | :--- |
| `:core:parser-api` | `DocumentParserRegistryTest` | Verifies parser registration, MIME type lookup, and fallback handling. |
| `:feature:parser-docx` | `DocxDocumentParserTest` | Tests OpenXML zip extraction, heading level mapping, inline formatting, table parsing, and list item detection. |
| `:feature:parser-pdf` | `PdfBoxPageExtractorTest` | Verifies PDFBox text extraction and glyph bounding box generation. |
| `:feature:parser-pdf` | `PdfDocumentParserTest` | End-to-end PDF parsing pipeline and node emission. |
| `:feature:parser-pdf` | `SpatialLayoutSegmenterTest` | Tests two-column paper separation, table grid detection, and font-size heading inference. |
| `:feature:viewer` | `DocumentViewerViewModelTest` | Tests document loading state transitions, virtual pagination calculation, search query matching, and bookmark state. |
| `:app` | `DocumentHistoryRepositoryTest` | Tests JSON serialization, file deletion on record removal, and history deduplication. |
| `:app` | `CrashReportTest` | Verifies Firestore JSON schema formatting, RAM diagnostics collection, and JSON deserialization. |

### 9.2 Testing Gaps
- **Zero Android Instrumentation Tests (`androidTest`)**: No tests exist to verify Compose rendering or accessibility semantics under Android OS runtime.
- **Zero TalkBack Semantics Verification Tests**: No automated tests using Compose UI Test rule (`onNodeWithText`, `assertIsHeading`, `assertContentDescriptionEquals`) to guarantee that TalkBack gestures receive the expected accessibility events.
- **No PDFBox Native Memory Leak Tests**: Large 100+ page PDF extraction is not tested for heap consumption or bitmap exhaustion.

---

## 10. Known Issues, Codebase Debts, and Gaps vs Reality

### 10.1 High-Priority Architectural Debts
1. **Unpersisted User Preferences**:
   - `fontScale`, `hapticsEnabled`, `ttsSpeed`, and `ttsPitch` are stored in Compose state in `AppNavigationShell.kt`.
   - **Impact**: Every time the user closes or rotates the app, their customized font scale and haptic settings reset to default values.
   - **Remediation**: Migrate to Jetpack DataStore Preferences.

2. **In-Memory Bookmarks**:
   - Bookmarks added in the Reader are held in `DocumentViewerViewModel._bookmarks` (`MutableStateFlow`).
   - **Impact**: Completely lost on app process death or when opening a new document.
   - **Remediation**: Persist bookmarks alongside `DocumentRecord` in `DocumentHistoryRepository` or a dedicated Room database.

3. **Missing Built-In TTS Engine**:
   - The Settings screen advertises "Speech Rate" and "Speech Pitch" sliders, creating an expectation that CORE can speak text aloud independently of TalkBack.
   - **Reality**: CORE has no audio service, no `android.speech.tts.TextToSpeech` instance, and no media playback notification.
   - **Remediation**: Either integrate Android TTS with background playback controls, or remove the sliders and clarify that TalkBack handles speech.

4. **Lack of Internationalization (i18n)**:
   - `app/src/main/res/values/strings.xml` contains only `<string name="app_name">CORE</string>`.
   - **Impact**: All button descriptions, dialog titles, and TalkBack announcements are hardcoded in English, preventing multilingual accessibility.

5. **Memory Footprint for Large Files**:
   - `DocxDocumentParser` and `PdfBoxPageExtractor` read file streams and load entire XML DOMs and PDF vector lists into RAM at once.
   - `DocumentNode.Image` stores raw image bytes (`ByteArray?`) in memory.
   - **Impact**: Ingesting a 50MB PDF or a DOCX with dozens of embedded high-resolution images can trigger OutOfMemory (OOM) errors on low-tier devices.

---

## 11. Status Matrix of All Features & Modules

| Component / Feature | File / Location | Implementation Status | Reality Description |
| :--- | :--- | :--- | :--- |
| **DOCX Parser** | `feature:parser-docx/.../DocxDocumentParser.kt` | **Implemented & Working** | Full OpenXML zip streaming, DOM extraction, headings, spans, tables, lists, images. |
| **PDF Vector Parser** | `feature:parser-pdf/.../PdfDocumentParser.kt` | **Implemented & Working** | PDFBox-Android extraction with two-column and table layout segmentation. |
| **PDF OCR Engine** | `feature:parser-pdf/.../extractor/PdfPageExtractor.kt` | **Documented but Missing** | Interface exists; no OCR implementation (Tesseract / ML Kit) is present. Image PDFs fail. |
| **Table Inspector** | `feature:viewer/.../TableInteractiveViewer.kt` | **Implemented & Working** | Dedicated modal for cell-by-cell navigation with TalkBack coordinate announcements and haptics. |
| **Virtual Pagination** | `feature:viewer/.../DocumentViewerViewModel.kt` | **Implemented & Working** | Physical pages for PDF; synthetic 16-node pages for DOCX. |
| **Fast Scroll Scrubber** | `feature:viewer/.../FastScrollScrubber.kt` | **Implemented & Working** | Draggable slider with live floating page indicator pill. |
| **In-Document Search** | `feature:viewer/.../SearchTopBar.kt` | **Implemented & Working** | Case-insensitive matching, match navigation, auto-scrolling to active hit. |
| **Text Zoom / Scale** | `feature:viewer/.../FontScaleBottomSheet.kt` | **Implemented & Working** | 80% to 180% text scale dynamically applied to composables. |
| **Bookmarks Feature** | `app/.../BookmarksScreen.kt` | **Partially Implemented** | UI exists and jumps to node index, but bookmarks are stored in RAM only and vanish on exit. |
| **Settings Screen** | `app/.../SettingsScreen.kt` | **Partially Implemented** | Visual and haptic toggles work in RAM; TTS sliders are unwired stubs; settings do not persist. |
| **TTS Audio Playback** | `app/.../SettingsScreen.kt` | **Stub / Unwired** | UI sliders present; zero TTS audio playback code exists in the reader engine. |
| **Library Management** | `app/.../LibraryScreen.kt` | **Implemented & Working** | Search filter, persistent JSON storage, cached sandbox file management, deletion. |
| **Crash & Bug Reporting**| `app/.../FirebaseCrashReporter.kt` | **Implemented & Working** | Global uncaught hook, in-app modal, local JSON queuing, Firestore REST dispatch. |
| **Navigation Compose** | `gradle/libs.versions.toml` | **Dead Code / Unused** | Declared in catalog, but app uses custom state machine in `AppNavigationShell.kt`. |
| **Apache POI Library** | `gradle/libs.versions.toml` | **Dead Config** | Declared in version catalog; not included in any module `build.gradle.kts`. |

---

## 12. Strategic Open Questions for Product & Engineering

1. **TTS Strategy**: Should CORE remain strictly a **semantic feeder for TalkBack**, or should it become a **self-voicing document player** with a native Android `TextToSpeech` engine, play/pause controls, background audio playback, and word highlighting?
2. **Persistence Migration**: Should we introduce **Jetpack DataStore Preferences** for user settings (font scale, haptics) and **Room Database** for document history and bookmarks, replacing the manual JSON files?
3. **Scanned PDF Support**: What is the designated strategy for image-only PDFs? Should we integrate **Google ML Kit Text Recognition** for on-device OCR under the existing `PdfPageExtractor` interface?
4. **Memory Management**: For large documents with embedded images, should `DocumentNode.Image` be refactored to store disk file paths rather than `ByteArray` to reduce heap pressure?
5. **Internationalization**: When should string externalization to `strings.xml` take place to enable Spanish, Hindi, French, and other localized TalkBack experiences?

---
*Blueprint compiled from direct static and dynamic analysis of the CORE repository.*
