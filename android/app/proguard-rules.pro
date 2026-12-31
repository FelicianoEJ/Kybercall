# Keep UniFFI / JNA callbacks and generated structures intact
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class uniffi.kybercall_ffi.** { *; }
-keep class net.felicianoej.kybercall.bridge.** { *; }
