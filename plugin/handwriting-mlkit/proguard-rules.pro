# Match the other Kotlin plugins: keep class names so AIDL binder dispatch and
# the manifest service entry point are not affected by minification.
-dontobfuscate

# Keep the AIDL provider service entry point; the manifest references it by name.
-keep class org.fcitx.fcitx5.android.plugin.handwriting_mlkit.MainService { *; }

# Preserve line numbers for crash diagnosis without logging user ink.
-keepattributes SourceFile,LineNumberTable
