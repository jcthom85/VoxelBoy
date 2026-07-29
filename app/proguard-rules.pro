# The native library resolves JNI entry points by mangled name
# (Java_com_voxelboy_NativeEmulator_nativeCreate and friends), so neither the
# class nor its native methods may be renamed.
-keep class com.voxelboy.NativeEmulator {
    native <methods>;
    private static native <methods>;
}

# Belt and braces: any native method anywhere keeps its name.
-keepclasseswithmembernames class * {
    native <methods>;
}
