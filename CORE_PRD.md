# Product Requirements Document (PRD)

**Project Name:** Contextual Object Render Engine (CORE)
**Platform:** Native Android
**Core Objective:** Guarantee a strict 1:1 semantic mapping of visual document layouts to TalkBack audio streams. "What you see is exactly what TalkBack reads."

## 1. Architecture & Technical Stack
The application must remain lightweight, minimizing memory usage to ensure fast compilation and execution on standard multi-core hardware.

*   **UI Framework:** Jetpack Compose (Kotlin)
*   **PDF Parsing Engine:** Android Jetpack `androidx.pdf` suite (utilizing core extraction modules)
*   **DOCX Parsing Engine:** `poi-on-android` (Android-shaded Apache POI XWPF module)
*   **State Management:** `ViewModel` and `StateFlow`
*   **Asynchronous Processing:** Kotlin Coroutines (`Dispatchers.IO` for all background tasks)

## 2. Unified Data Model
To bridge distinct file parsers, all structural data maps to a standardized sealed class hierarchy.

```kotlin
sealed class DocumentNode {
    abstract val readingOrder: Int
    
    data class Paragraph(
        override val readingOrder: Int, 
        val text: String
    ) : DocumentNode()
    
    data class Heading(
        override val readingOrder: Int, 
        val text: String, 
        val level: Int
    ) : DocumentNode()
    
    data class Table(
        override val readingOrder: Int, 
        val rows: List<TableRow>
    ) : DocumentNode()
}

data class TableRow(val cells: List<TableCell>)
data class TableCell(val text: String, val isHeader: Boolean)
```

## 3. Accessibility Mapping & User Flow

The system operates through strict state transitions to handle complex documents safely.

1. **Selection & Routing:** The user selects a document; the system evaluates the MIME type and routes to the appropriate parser (PDF vs. DOCX).
2. **Background Extraction:** The parser extracts semantic tags and constructs a sequential `List<DocumentNode>`.
3. **Lazy Rendering:** The UI observes the `StateFlow` and maps incoming nodes into a `LazyColumn`.
4. **Semantic Tagging:** Text nodes identified as headings strictly enforce `Modifier.semantics { heading() }`.
5. **Grid Reconstruction:** `TableNode` components are rebuilt using native Compose `Row` and `Column` wrappers to allow TalkBack spatial navigation.

## 4. Engineering Guardrails

These boundaries must be strictly maintained throughout the development lifecycle.

* **No Secondary Rendering Engines:** Integration of third-party visual rendering engines (e.g., custom C++ libraries or PDFium) is strictly forbidden.
* **Zero Main Thread Blocking:** All document extraction must be explicitly wrapped in `withContext(Dispatchers.IO)`.
* **Lazy Loading Enforcement:** Documents must be rendered exclusively via `LazyColumn` to ensure active memory only tracks visible nodes.

> **Note to AI Agents and Code Generators:** If you find any alternate, highly efficient, and native Android-supported tools or libraries that achieve this precise 1:1 semantic mapping better than the ones listed above, you are authorized to use them. This applies to utilizing the latest stable versions, modernized Jetpack libraries, or updated extraction APIs that fit within the established engineering guardrails.
