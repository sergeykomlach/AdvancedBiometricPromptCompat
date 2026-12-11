-dontwarn android.hardware.biometrics.CryptoObject
-dontwarn android.hardware.face.FaceManager$AuthenticationCallback
-dontwarn android.hardware.face.FaceManager$AuthenticationResult
-dontwarn android.hardware.face.FaceManager
-dontwarn android.hardware.face.OppoMirrorFaceManager$AuthenticationCallback
-dontwarn android.hardware.face.OppoMirrorFaceManager$AuthenticationResult
-dontwarn android.hardware.face.OppoMirrorFaceManager
-dontwarn android.hardware.iris.IrisManager$AuthenticationCallback
-dontwarn android.hardware.iris.IrisManager$AuthenticationResult
-dontwarn android.hardware.iris.IrisManager
-dontwarn android.os.ServiceManager
-dontwarn com.hihonor.android.facerecognition.FaceRecognizeManager$FaceRecognitionAbility
-dontwarn com.hihonor.android.facerecognition.FaceRecognizeManager$FaceRecognizeCallback
-dontwarn com.hihonor.android.facerecognition.FaceRecognizeManager
-dontwarn com.huawei.facerecognition.FaceRecognizeManager$FaceRecognitionAbility
-dontwarn com.huawei.facerecognition.FaceRecognizeManager$FaceRecognizeCallback
-dontwarn com.huawei.facerecognition.FaceRecognizeManager
-dontwarn com.huawei.facerecognition.FaceManager
-dontwarn com.huawei.facerecognition.FaceManager$AuthenticationCallback
-dontwarn com.huawei.facerecognition.FaceManager$AuthenticationResult
-dontwarn com.huawei.facerecognition.FaceManager$CryptoObject
-dontwarn com.huawei.facerecognition.HwFaceManagerFactory
-dontwarn com.samsung.android.bio.face.SemBioFaceManager$AuthenticationCallback
-dontwarn com.samsung.android.bio.face.SemBioFaceManager$AuthenticationResult
-dontwarn com.samsung.android.bio.face.SemBioFaceManager$CryptoObject
-dontwarn com.samsung.android.bio.face.SemBioFaceManager
-dontwarn com.samsung.android.bio.face.Face
-dontwarn com.samsung.android.camera.iris.SemIrisManager$AuthenticationCallback
-dontwarn com.samsung.android.camera.iris.SemIrisManager$AuthenticationResult
-dontwarn com.samsung.android.camera.iris.SemIrisManager$CryptoObject
-dontwarn com.samsung.android.camera.iris.SemIrisManager
-dontwarn com.samsung.android.camera.iris.Iris
-dontwarn com.samsung.android.fingerprint.FingerprintEvent
-dontwarn com.samsung.android.fingerprint.FingerprintIdentifyDialog$FingerprintListener
-dontwarn com.samsung.android.fingerprint.FingerprintManager$EnrollFinishListener
-dontwarn com.samsung.android.fingerprint.FingerprintManager
-dontwarn com.samsung.android.fingerprint.IFingerprintClient$Stub
-dontwarn com.samsung.android.fingerprint.IFingerprintClient

# Preserve the consumer-supplied SDK and matching Huawei system API.
-keep class com.huawei.facerecognition.** { *; }
-keep interface com.huawei.facerecognition.** { *; }
-keep class com.huawei.security.localauthentication.** { *; }
-keep interface com.huawei.security.localauthentication.** { *; }
# Keep optional vendor references behind the adapter when optimizing a consumer without the SDK.
-keep,allowobfuscation class dev.skomlach.biometric.compat.engine.internal.face.huawei.impl.HuaweiSdkAdapter** { *; }

-keep class com.tencent.soter.core.** { *; }
-keep interface com.tencent.soter.core.** { *; }
-keep class com.tencent.soter.soterserver.** { *; }
-keep interface com.tencent.soter.soterserver.** { *; }

# R8 recognizes Java ServiceLoader usage and adapts META-INF/services to the
# obfuscated interface and implementation names. Keep only constructors so the
# providers cannot be removed before that rewrite.
-keep,allowoptimization,allowobfuscation class * extends dev.skomlach.biometric.compat.custom.SoftwareBiometricProvider { <init>(); }
