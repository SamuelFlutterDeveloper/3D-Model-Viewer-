# Add project specific ProGuard rules here.
# Filament and gltfio rely on JNI callbacks and native field/method lookups.
-keep class com.google.android.filament.** { *; }
-dontwarn com.google.android.filament.**
