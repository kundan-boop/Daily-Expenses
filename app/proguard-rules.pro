# ProGuard / R8 Rules for Daily Expense & Ledger

# Keep all Room entities, DAOs, migrations, and database classes
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class com.example.data.** { *; }
-keepclassmembers class * {
    @androidx.room.PrimaryKey *;
    @androidx.room.ColumnInfo *;
    @androidx.room.Index *;
    @androidx.room.ForeignKey *;
    @androidx.room.TypeConverters *;
}
-dontwarn androidx.room.paging.**
-dontwarn androidx.paging.**

# Keep domain models & shared formatters/utilities
-keep class com.example.domain.** { *; }
-keep class com.example.utils.BackupManager$* { *; }
-keep class com.example.ui.DailyExpenseViewModel$* { *; }

-keepattributes Signature
-keepattributes *Annotation*
-keepattributes InnerClasses,EnclosingMethod

# Keep Coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
-dontwarn kotlinx.coroutines.**

# Keep WorkManager Workers & Startup Initializers
-keep class * extends androidx.work.CoroutineWorker
-keep class * extends androidx.work.Worker
-keep class * extends androidx.work.ListenableWorker
-keep class com.example.work.** { *; }

# Keep Biometric, DocumentFile, OkHttp & Coil runtime hooks
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn coil.**
-keep class androidx.biometric.** { *; }
-keep class androidx.documentfile.** { *; }

# PdfBox Android pulls desktop/optional crypto & AWT classes on JVM; ignore missing desktop stubs
-dontwarn com.tom_roush.pdfbox.**
-dontwarn com.tom_roush.fontbox.**
-dontwarn org.bouncycastle.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn org.apache.commons.logging.**

# Keep security, Credential Manager & Google Drive OAuth runtime classes
-keep class com.example.security.** { *; }
-keep class androidx.credentials.** { *; }
-dontwarn androidx.credentials.**
-keep class com.google.android.libraries.identity.googleid.** { *; }
-dontwarn com.google.android.libraries.identity.googleid.**
-keep class com.google.android.gms.auth.** { *; }
-dontwarn com.google.android.gms.auth.**

# Preserve line numbers for crash debugging
-keepattributes SourceFile,LineNumberTable
