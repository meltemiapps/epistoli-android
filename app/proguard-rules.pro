# Called from native code.
-keep class go.** { *; }
-keep class pgpbridge.** { *; }
-keep class net.zetetic.database.** { *; }
# Nothing is hidden: the source is public. Names in crash reports stay readable.
-dontobfuscate
