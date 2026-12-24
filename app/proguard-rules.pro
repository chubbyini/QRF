# Keep SQLCipher JNI methods and database classes
-keep class net.zetetic.database.** { *; }

# Keep WorkManager worker classes instantiated via reflection
-keep class com.qrf.app.data.worker.** { *; }

# Keep Room entities, DAOs, and query projection POJOs
-keep class com.qrf.app.data.db.** { *; }

# Keep Biometric classes
-keep class androidx.biometric.** { *; }

# Preserve source file and line numbers for readable crash diagnostics
-keepattributes SourceFile,LineNumberTable
