# Keep ICS model field names readable in crash logs (they mirror iCalendar property names).
-keepattributes SourceFile,LineNumberTable

# Closed Pro module is discovered through ServiceLoader; keep the service file
# and whatever implementation the play artifact ships.
-keep class * implements com.monthbird.app.pro.api.ProModule { *; }
-keepnames class * implements com.monthbird.app.pro.api.ProModule
-keep class com.monthbird.app.pro.** { *; }

# Tink probes Android 16 HPKE classes reflectively; they are optional.
-dontwarn android.crypto.hpke.**
