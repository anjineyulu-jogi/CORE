# Contextual Object Render Engine (CORE)

[![Android CI](https://github.com/anjineyulu-jogi/CORE/actions/workflows/android-ci.yml/badge.svg)](https://github.com/anjineyulu-jogi/CORE/actions/workflows/android-ci.yml)
[![Platform](https://img.shields.io/badge/Platform-Android%208.0%2B%20(API%2026%2B)-brightgreen.svg)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.3.0-blue.svg)](https://kotlinlang.org)
[![Compose](https://img.shields.io/badge/Jetpack%20Compose-2024.12.01%20BOM-purple.svg)](https://developer.android.com/jetpack/compose)

**CORE** guarantees a strict 1:1 semantic mapping of visual document layouts to TalkBack audio streams.
> *"What you see is exactly what TalkBack reads."*

---

## 🏛 Architecture & Multi-Module Structure

CORE is engineered according to Clean Architecture principles, isolating document extraction engines from UI presentation and unified domain models:

```
CORE/
├── app/                        # Application shell (MainActivity, Theme, System Intents)
├── core/
│   ├── model/                  # Pure domain model (DocumentNode, TableRow, TableCell)
│   └── parser-api/             # DocumentParser contract & DocumentParserRegistry
└── feature/
    ├── parser-pdf/             # Native PDF stream extraction (Zero third-party C++/PDFium)
    ├── parser-docx/            # OpenXML WordprocessingML extraction (w:p, w:tbl)
    └── viewer/                 # Jetpack Compose UI (LazyColumn & TalkBack Semantics)
```

```mermaid
graph TD
    App[":app"] --> Viewer[":feature:viewer"]
    App --> ParserPdf[":feature:parser-pdf"]
    App --> ParserDocx[":feature:parser-docx"]
    
    Viewer --> CoreModel[":core:model"]
    Viewer --> ParserApi[":core:parser-api"]
    
    ParserPdf --> ParserApi
    ParserPdf --> CoreModel
    
    ParserDocx --> ParserApi
    ParserDocx --> CoreModel
    
    ParserApi --> CoreModel
```

### Module Responsibilities
- **`:core:model`**: Houses the unified sealed class hierarchy (`DocumentNode.Heading`, `DocumentNode.Paragraph`, `DocumentNode.Table`) and document metadata. Has zero external dependencies.
- **`:core:parser-api`**: Defines the `DocumentParser` interface and `DocumentParserRegistry` for MIME-based parser resolution with mandatory background execution.
- **`:feature:parser-pdf`**: Native Android text stream and token decoder. Does **not** include any heavyweight C++ rendering engines or PDFium binaries.
- **`:feature:parser-docx`**: Native OpenXML XML parser extracting styles, runs, headings, and table structures directly from `word/document.xml`.
- **`:feature:viewer`**: Complete Jetpack Compose viewer featuring the `LazyColumn` memory guardrail, TalkBack semantic landmarks, interactive outline drawer, font zoom, and keyword search.
- **`:app`**: Assembles the parser registry, provides the Material 3 theme, handles `ActivityResultContracts.OpenDocument`, and processes system-wide `VIEW` intents.

---

## ✨ Features

### 1. Strict 1:1 TalkBack Semantic Mapping
- **Heading Landmarks**: Every heading enforces `Modifier.semantics { heading() }`, enabling TalkBack users to jump between sections using standard heading navigation gestures.
- **Spatial Grid Navigation**: Tables are reconstructed using native Compose `Row` and `Column` with `collectionInfo` and `collectionItemInfo`. When navigating cells, TalkBack announces:
  `"Target Semantics: Modifier.semantics { heading() }, Row 2, Column 2"`.
- **Sequential Reading Order**: Text nodes preserve structural sequential order, preventing visual-order jumps.

### 2. Interactive Table of Contents (Outline Drawer)
- Slide-out navigation drawer displaying the document outline with hierarchical heading indentation (H1–H6).
- Tapping any heading smoothly animates the document scroll directly to that section.

### 3. Accessibility Font Zoom & Scaling
- Live modal slider adjusting typography scale between **80% and 180%** in real-time across all headings, paragraphs, and tables.
- Quick preset chips (`80%`, `100%`, `130%`, `160%`) and live text preview.

### 4. In-Document Keyword Search
- TopAppBar search bar with instant query matching.
- Live hit counter (`Match X of Y`) with Next (`↓`) and Previous (`↑`) match navigation.
- Highlighted text occurrences across all document nodes.

### 5. Engineering Guardrails
- **No Secondary Rendering Engines**: Zero custom C++ / PDFium binaries.
- **Zero Main Thread Blocking**: All extraction is strictly wrapped in `withContext(Dispatchers.IO)`.
- **Lazy Loading Enforcement**: Documents are rendered exclusively through `LazyColumn` with stable item keys.

---

## 🚀 Getting Started

### Prerequisites
- **JDK**: Java 21+
- **Android SDK**: Compile SDK 35 / Min SDK 26
- **Gradle**: 8.13 (via included Gradle Wrapper)

### Build & Run
```bash
# Clone the repository
git clone https://github.com/anjineyulu-jogi/CORE.git
cd CORE

# Run unit tests across all modules
./gradlew testDebugUnitTest

# Assemble debug APK
./gradlew assembleDebug

# Install and launch on connected device or emulator
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.core.app/.MainActivity
```

---

## 🧪 Testing & Verification

Unit tests are included in each module:
- `:core:parser-api`: Verifies dynamic parser routing and MIME resolution.
- `:feature:parser-pdf`: Tests stream token decoding and heading/paragraph mapping.
- `:feature:parser-docx`: Tests OpenXML extraction of headings, paragraphs, and tables with header flags.

Run all tests:
```bash
./gradlew test
```

---

## 📄 License
**Proprietary and Confidential.** Copyright © 2026 Contextual Object Render Engine (CORE). All Rights Reserved.
Unauthorized copying, distribution, or commercial use is strictly prohibited. See the [LICENSE](LICENSE) file for details.
