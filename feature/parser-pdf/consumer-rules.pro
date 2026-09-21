# Preserve PDFBox classes and resources
-keep class com.tom_roush.pdfbox.** { *; }
-keep class org.apache.fontbox.** { *; }
-dontwarn com.tom_roush.pdfbox.**
-dontwarn org.apache.fontbox.**

# Preserve public API of parser-pdf
-keep class com.core.parser.pdf.** { *; }
