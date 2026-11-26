package io.github.glassesapp;

import io.github.alexskuznetsov.xrspatial.EyeFrame;
import io.github.alexskuznetsov.xrspatial.PoseSample;

/**
 * Makes an {@link EyeFrame}. Its constructor is Kotlin-internal to the xrspatial module, which Kotlin code in
 * this app can't call, but Java can (Kotlin's "internal" is public in the compiled class): the only reason this
 * file is Java. Used by {@link Steady} to hand the scene a frame with a smoothed head pose.
 */
final class EyeFrames {
    private EyeFrames() {}

    static EyeFrame of(int eye, float[] view, float[] projection, int width, int height, PoseSample head) {
        return new EyeFrame(eye, view, projection, width, height, head);
    }
}
