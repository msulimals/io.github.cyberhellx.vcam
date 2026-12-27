-dontwarn io.github.libxposed.annotation.**
-adaptresourcefilecontents META-INF/xposed/java_init.list

-keep,allowoptimization,allowobfuscation public class * extends io.github.libxposed.api.XposedModule {
    public <init>();
}
-keep class com.example.xposed.SelfHookStatus { *; }

-repackageclasses 'o'
-allowaccessmodification

-renamesourcefileattribute SourceFile
-keepattributes !LineNumberTable,!SourceFile

-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}
