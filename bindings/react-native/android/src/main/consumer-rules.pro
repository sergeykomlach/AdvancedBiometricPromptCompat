# RN 0.82 registers this JNI class on startup, including in minified builds.
-keep,includedescriptorclasses class com.facebook.react.devsupport.CxxInspectorPackagerConnection { native <methods>; }
