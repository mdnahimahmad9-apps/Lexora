# Lexora keep rules
-keep class com.lexora.app.books.NativeCore { *; }
-keep class com.tom_roush.pdfbox.** { *; }
-dontwarn com.tom_roush.pdfbox.**
-keep class com.googlecode.tesseract.android.** { *; }
-keep class org.apache.pdfbox.** { *; }
-keep class com.ibm.icu.** { *; }
