# Preserve line numbers for crash diagnostics
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Room database & entities (generated implementations referenced reflectively by Room.databaseBuilder)
-keep class * extends androidx.room.RoomDatabase {
    <init>();
}
-keep @androidx.room.Entity class * {
    <fields>;
    <init>(...);
}
-keep @androidx.room.Dao interface * { *; }
-dontwarn androidx.room.paging.**

# Preserve enum values()/valueOf() used by Room status mapping & codec deserializers
-keepclassmembers enum com.example.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# OkHttp optional TLS provider classes not bundled on Android
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**

# Preserve Kotlin Metadata for Compose/Room/coroutines compatibility
-keep class kotlin.Metadata { *; }
