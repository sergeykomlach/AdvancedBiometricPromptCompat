package com.huawei.facerecognition;

import android.content.Context;

/** Compile-time declaration for the optional Huawei LocalAuthentication SDK. */
public final class HwFaceManagerFactory {
    private HwFaceManagerFactory() {}

    public static FaceManager getFaceManager(Context context) {
        throw new UnsupportedOperationException("Compile-time declaration");
    }
}
