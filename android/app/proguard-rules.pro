# Keep UniFFI / JNA callbacks and generated structures intact
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class uniffi.scytale_ffi.** { *; }
-keep class org.scytale.app.bridge.** { *; }
