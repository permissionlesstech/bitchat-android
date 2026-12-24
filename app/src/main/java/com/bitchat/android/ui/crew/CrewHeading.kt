package com.bitchat.android.ui.crew

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlin.math.abs
import kotlin.math.roundToInt

/** Compass math for the crew radar, kept free of Android so that it can be tested. */
internal object CrewHeading {
    /** How much of each new reading moves the shown heading, to calm sensor jitter. */
    const val SMOOTHING = 0.2f
    /** Changes smaller than this are not shown, so that a resting phone does not redraw. */
    const val MIN_CHANGE_DEGREES = 0.5f

    /** [degrees] brought into `0 until 360`. */
    fun normalize(degrees: Float): Float = ((degrees % 360f) + 360f) % 360f

    /** The shortest turn from [from] to [to], in `-180..180` degrees. */
    fun shortestTurn(from: Float, to: Float): Float {
        val turn = normalize(to - from)
        return if (turn > 180f) turn - 360f else turn
    }

    /** [previous] moved toward [reading] along the shortest way round. */
    fun smooth(previous: Float?, reading: Float): Float =
        if (previous == null) normalize(reading)
        else normalize(previous + shortestTurn(previous, reading) * SMOOTHING)

    /** Where something at true [bearing] lies on screen, with the phone pointing to [heading]. */
    fun onScreen(bearing: Double, heading: Float?): Float =
        normalize(bearing.toFloat() - (heading ?: 0f))
}

/** Whether the device can tell which way it points. */
internal fun hasCompass(context: Context): Boolean =
    context.getSystemService(SensorManager::class.java)
        ?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null

/**
 * The true heading the top of the phone points to, in degrees from north, or null when the
 * compass is off, missing, backgrounded or not yet read. Listens only while started and [enabled].
 *
 * [referenceLatitude] and [referenceLongitude] correct magnetic to true north for where the radar
 * is centered; computed on the device only and memoized so clock ticks do not recompute the model.
 */
@Composable
internal fun rememberDeviceHeading(
    enabled: Boolean,
    referenceLatitude: Double?,
    referenceLongitude: Double?
): State<Float?> {
    val context = LocalContext.current
    val view = LocalView.current
    val heading = remember { mutableStateOf<Float?>(null) }
    // Quantize to ~0.01° (~1 km) so tiny GPS drift does not rebuild GeomagneticField on each fix.
    val latBucket = referenceLatitude?.let { (it * 100.0).roundToInt() }
    val lonBucket = referenceLongitude?.let { (it * 100.0).roundToInt() }
    val cachedDeclination = remember(latBucket, lonBucket) {
        if (referenceLatitude != null && referenceLongitude != null) {
            GeomagneticField(
                referenceLatitude.toFloat(),
                referenceLongitude.toFloat(),
                0f,
                System.currentTimeMillis()
            ).declination
        } else {
            0f
        }
    }
    val declination = rememberUpdatedState(cachedDeclination)
    LifecycleStartEffect(enabled, context) {
        val sensors = context.getSystemService(SensorManager::class.java)
        val rotationSensor = sensors?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (!enabled || sensors == null || rotationSensor == null) {
            heading.value = null
            return@LifecycleStartEffect onStopOrDispose { }
        }
        val rotation = FloatArray(9)
        val remapped = FloatArray(9)
        val orientation = FloatArray(3)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(rotation, event.values)
                // The screen's top, whichever way the display is turned.
                val (axisX, axisY) = when (view.display?.rotation) {
                    Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                    Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
                    Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
                    else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
                }
                SensorManager.remapCoordinateSystem(rotation, axisX, axisY, remapped)
                SensorManager.getOrientation(remapped, orientation)
                val reading = Math.toDegrees(orientation[0].toDouble()).toFloat() + declination.value
                val previous = heading.value
                val next = CrewHeading.smooth(previous, reading)
                if (previous == null ||
                    abs(CrewHeading.shortestTurn(previous, next)) >= CrewHeading.MIN_CHANGE_DEGREES
                ) {
                    heading.value = next
                }
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        sensors.registerListener(listener, rotationSensor, SensorManager.SENSOR_DELAY_UI)
        onStopOrDispose {
            sensors.unregisterListener(listener)
            heading.value = null
        }
    }
    return heading
}
