# Crash Guard release shrinking.
# All app classes are kept: this is a safety app and we cannot run the
# minified APK on a device here. Unused library code and resources are
# still removed.

-keep class dev.sahilkashid.crashguard.** { *; }
-keepclassmembers class dev.sahilkashid.crashguard.** { *; }

# Play services (Activity Recognition and Fused Location). Library consumer
# rules already ship; keep the package as well so PendingIntent result
# extractors and AIDL stubs cannot be stripped.
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.android.gms.**
-dontwarn com.google.android.odml.**

# Compose libraries already ship consumer rules. Keep the runtime entry
# points used by reflected or generated callers.
-keep class androidx.compose.runtime.** { *; }
-dontwarn androidx.compose.**
