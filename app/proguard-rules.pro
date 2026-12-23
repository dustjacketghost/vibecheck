# Rules for the code shrinker (R8), which leaves out code the app never uses so the APK is smaller.
#
# Names are kept as written. The debug log names the kind of error when something goes wrong
# ("SocketTimeoutException", "SpotifyException"), and renaming would turn those into letters.
-dontobfuscate

# Keeps file names and line numbers in error reports.
-keepattributes SourceFile,LineNumberTable

# The speech engine's native part finds these classes and their fields by name.
-keep class com.k2fsa.sherpa.onnx.** { *; }
