# JNI: libawg registers natives on this class and calls protect(I)Z on it.
-keep class io.github.rgoogoonani.wgclient.engine.awg.AwgNative {
    native <methods>;
    static boolean protect(int);
}
# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keepclassmembers @kotlinx.serialization.Serializable class ** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-dontnote kotlinx.serialization.**
# Glance creates widget action callbacks by class name.
-keep class * implements androidx.glance.appwidget.action.ActionCallback { <init>(); }
