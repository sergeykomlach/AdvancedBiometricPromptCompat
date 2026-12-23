# Firebase keeps registrar names. R8 full mode also needs their reflective constructors.
-keepclassmembers class com.google.mlkit.** implements com.google.firebase.components.ComponentRegistrar {
    public <init>();
}
# LiteRT uses WorkManager. Room instantiates this generated class by reflection.
-keepclassmembers class androidx.work.impl.WorkDatabase_Impl { public <init>(); }
