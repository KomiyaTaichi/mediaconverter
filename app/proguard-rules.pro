# ProGuard / R8 optimization & keep rules for 媒體轉換 (com.komiya.mediaconverter)

# Keep Room entities, DAOs, and database subclasses (Room also ships consumer rules)
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class * extends androidx.room.RoomDatabase { *; }

# Keep Kotlin metadata & coroutines cleanly
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keepclassmembers class kotlinx.coroutines.internal.** { *; }

# Keep Coil image loader classes invoked reflectively
-dontwarn coil.**
-keep class coil.request.** { *; }

# Keep AndroidX / Compose runtime safe
-dontwarn androidx.compose.**

# jump3r includes desktop lowlevel wrappers referencing javax.sound.sampled (unused on Android)
-dontwarn javax.sound.sampled.**

