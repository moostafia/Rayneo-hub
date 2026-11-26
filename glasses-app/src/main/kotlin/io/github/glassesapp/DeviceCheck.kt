package io.github.glassesapp

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/** Tells the RayNeo glasses apart from a phone, so an app installed on the wrong one explains itself. */
object DeviceCheck {
    /** True on RayNeo glasses (listed in Android Studio as "RayNeo ARGF20"). */
    fun isGlasses(): Boolean {
        val id = "${Build.MANUFACTURER} ${Build.BRAND} ${Build.MODEL} ${Build.DEVICE} ${Build.PRODUCT}".lowercase()
        return "rayneo" in id || "argf" in id || "ffalcon" in id
    }

    /** True on an ordinary phone: it can make calls and isn't the glasses. */
    fun isPhone(context: Context): Boolean =
        !isGlasses() && context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)

    fun showWrongDevice(activity: Activity, title: String, body: String) {
        val pad = (24 * activity.resources.displayMetrics.density).toInt()
        activity.setContentView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.WHITE)
            addView(TextView(activity).apply {
                text = title
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                gravity = Gravity.CENTER
            })
            addView(TextView(activity).apply {
                text = body
                setTextColor(Color.DKGRAY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                gravity = Gravity.CENTER
                setPadding(0, pad / 2, 0, 0)
            })
        })
    }
}
