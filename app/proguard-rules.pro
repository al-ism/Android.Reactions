# R8 / ProGuard rules for Reaktions.
# AndroidX, Material, Coil and kotlinx.coroutines ship their own consumer rules.

# XLog resolves printers/formatters by class; it is small, so keep it intact.
-keep class com.elvishew.xlog.** { *; }

# Readable stack traces in exported logs.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
