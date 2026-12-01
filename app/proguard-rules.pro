# ProGuard / R8 Full Mode Rules for Daily Expense & Ledger

# Preserve Kotlin metadata, generics, annotations, and stacktrace line numbers under R8 full mode
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations
-keepattributes InnerClasses,EnclosingMethod
-keepattributes SourceFile,LineNumberTable
-keep class kotlin.Metadata { *; }

# Keep Entry Points (Application & MainActivity)
-keep class com.example.MainApplication { *; }
-keep class com.example.MainActivity { *; }

# Keep Room Database, Entities, DAOs, TypeConverters, and Query Tuples
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Database class * { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class com.example.data.** { *; }
-keepclassmembers class * {
    @androidx.room.PrimaryKey *;
    @androidx.room.ColumnInfo *;
    @androidx.room.Index *;
    @androidx.room.ForeignKey *;
    @androidx.room.TypeConverters *;
    @androidx.room.Embedded *;
    @androidx.room.Relation *;
    @androidx.room.Query *;
    @androidx.room.Insert *;
    @androidx.room.Update *;
    @androidx.room.Delete *;
}
-dontwarn androidx.room.paging.**
-dontwarn androidx.paging.**

# Keep ViewModels & their reflective Factory constructors under R8 full mode
-keep public class * extends androidx.lifecycle.ViewModel {
    public <init>(...);
}
-keep public class * extends androidx.lifecycle.AndroidViewModel {
    public <init>(android.app.Application, ...);
}
-keep class * implements androidx.lifecycle.ViewModelProvider$Factory {
    public <init>(...);
    public <methods>;
}
-keep class com.example.ui.**ViewModel { *; }
-keep class com.example.ui.**ViewModel$* { *; }
-keep class com.example.ui.AuthUiState { *; }
-keep class com.example.ui.UserProfile { *; }
-keep class com.example.ui.screens.BackupDisplayData { *; }

# Keep App Startup Initializers & ProfileInstaller
-keep class * implements androidx.startup.Initializer {
    public <init>();
    public *;
}

# Keep domain models & shared formatters/utilities
-keep class com.example.domain.** { *; }
-keep class com.example.utils.** { *; }

# Keep Coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
-dontwarn kotlinx.coroutines.**

# Keep WorkManager Workers & their reflective (Context, WorkerParameters) constructors
-keep public class * extends androidx.work.CoroutineWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep public class * extends androidx.work.Worker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep public class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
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

# Keep Security, Credential Manager, Google Identity & Google Play Services Auth
-keep class com.example.security.** { *; }
-keep class androidx.credentials.** { *; }
-keepnames class androidx.credentials.**
-dontwarn androidx.credentials.**
-keep class com.google.android.libraries.identity.googleid.** { *; }
-keepnames class com.google.android.libraries.identity.googleid.**
-dontwarn com.google.android.libraries.identity.googleid.**
-keep class com.google.android.gms.auth.** { *; }
-keep class com.google.android.gms.common.api.** { *; }
-dontwarn com.google.android.gms.auth.**
-dontwarn com.google.android.gms.common.**

# Keep Timber and APK Install Diagnostics handler
-keep class timber.log.** { *; }
-keep class com.example.diagnostics.** { *; }
