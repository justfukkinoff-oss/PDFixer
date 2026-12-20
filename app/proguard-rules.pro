# Keep Gson models used by draft recovery, saved rules, and AI JSON parsing.
-keep class com.pdfixer.app.domain.model.** { *; }
-keep class com.pdfixer.app.engine.ai.** { *; }

# ML Kit text recognition uses reflection internally.
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }
