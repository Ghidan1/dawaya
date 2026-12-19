# Dawaya keep rules (R8 shrink for a light APK)
-keep class com.ahmed.dawaya.** { *; }
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-dontwarn org.json.**
