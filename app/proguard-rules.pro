# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.kts.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Keep line numbers for readable crash reports, but hide the original file name.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Keep annotations & generic signatures (needed by Room, Kotlin reflection).
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions, EnclosingMethod

# ---------------------------------------------------------------------------
# Room
# ---------------------------------------------------------------------------
# Room generates implementations of the annotated classes; keep entities,
# DAOs and database classes themselves plus their generated *_Impl classes.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep @androidx.room.Database class * { *; }
-keep class androidx.room.RoomDatabase { *; }
-keep class androidx.room.Room { *; }

# Room resolves generic type arguments at runtime for suspend / Flow returns.
-keepclassmembers class * {
    @androidx.room.* <methods>;
}
-keep class androidx.room.util.* { *; }
-keep class androidx.sqlite.db.* { *; }
-keepclassmembers class * extends androidx.room.RoomDatabase {
    public <init>(...);
}

# Room TypeConverters shipped with the app.
-keep class com.autoledger.app.data.local.converter.** { *; }

# ---------------------------------------------------------------------------
# Domain models (shared contract, accessed reflectively by tests / serializers)
# ---------------------------------------------------------------------------
-keep class com.autoledger.app.model.** { *; }
-keepclassmembers class com.autoledger.app.model.** {
    <fields>;
    <init>(...);
    synthetic <methods>;
}
-keep enum com.autoledger.app.model.** { *; }

# Keep data class componentN / copy machinery used by Compose stability inference.
-keepclassmembers class com.autoledger.app.model.** {
    public static ** Companion;
    *** component1(...);
    *** component2(...);
    *** component3(...);
    *** component4(...);
    *** copy(...);
}

# ---------------------------------------------------------------------------
# Kotlin / coroutines
# ---------------------------------------------------------------------------
-keep class kotlin.Metadata { *; }
-keepclassmembers class kotlin.Metadata {
    public <methods>;
}
-dontwarn kotlin.**
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
-keepclassmembernames class kotlinx.** {
    volatile <fields>;
}
-dontwarn kotlinx.coroutines.**

# ---------------------------------------------------------------------------
# Application entry points referenced from the manifest
# ---------------------------------------------------------------------------
-keep class com.autoledger.app.AutoLedgerApp { *; }
-keep class com.autoledger.app.MainActivity { *; }
-keep class com.autoledger.app.capture.** { *; }
-keep class com.autoledger.app.quick.** { *; }
-keep class com.autoledger.app.update.** { *; }

# ML Kit Chinese text recognition & DataStore
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**
-keep class androidx.datastore.** { *; }
-dontwarn androidx.datastore.**

# Service / receiver subclasses are instantiated by the framework by name.
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Application

# NotificationListenerService / AccessibilityService callbacks.
-keepclassmembers class * extends android.service.notification.NotificationListenerService {
    public *;
}
-keepclassmembers class * extends android.accessibilityservice.AccessibilityService {
    public *;
}

# ---------------------------------------------------------------------------
# Compose
# ---------------------------------------------------------------------------
-keep class androidx.compose.runtime.** { *; }
-dontwarn androidx.compose.**

# ---------------------------------------------------------------------------
# Misc
# ---------------------------------------------------------------------------
# Keep native method names if any JNI is added later.
-keepclasseswithmembernames class * {
    native <methods>;
}

# Parcelable CREATOR fields.
-keepclassmembers class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator *;
}

# Enum valueOf / values used by name-based persistence.
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
