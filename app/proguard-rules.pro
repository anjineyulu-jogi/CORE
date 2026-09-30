# Application Proguard & R8 Obfuscation Rules for CORE

# 1. Preserve Crash Reporting Stacktraces while obfuscating classes
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# 2. Preserve Kotlin and Annotation metadata
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# 3. Preserve CORE Document Semantic Data Models
-keep class com.core.model.** { *; }
-keepclassmembers class com.core.model.** { *; }

# 4. Preserve Document History & Storage Models
-keep class com.core.app.data.** { *; }
-keepclassmembers class com.core.app.data.** { *; }

# 5. Preserve Parser API Registry & Parser Engine Entrypoints
-keep interface com.core.parser.api.** { *; }
-keep class com.core.parser.docx.DocxDocumentParser {
    public <init>();
    public <methods>;
}
-keep class com.core.parser.pdf.PdfDocumentParser {
    public <init>(...);
    public <methods>;
}
-keep class com.tom_roush.pdfbox.** { *; }
-keep class org.apache.fontbox.** { *; }
-dontwarn com.tom_roush.pdfbox.**
-dontwarn org.apache.fontbox.**

# 6. XML and DOM Parsing Libraries
-dontwarn javax.xml.parsers.**
-dontwarn org.w3c.dom.**
-keep class javax.xml.parsers.** { *; }
-keep class org.w3c.dom.** { *; }

# 7. Android Jetpack Compose & Material 3
-keep class androidx.compose.runtime.** { *; }
-keepclassmembers class androidx.compose.runtime.** { *; }
-dontwarn androidx.compose.**

# 8. Coroutines & Flow
-dontwarn kotlinx.coroutines.**

# 9. Sherpa ONNX Native Neural TTS Engine
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keepclassmembers class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn org.apache.commons.compress.**
