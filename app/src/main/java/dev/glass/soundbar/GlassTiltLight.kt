package dev.glass.soundbar

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Turns the edge light with the phone. The sensor only runs while the shade is open, so the home screen
 * and the lock screen cost no extra power.
 */
internal object GlassTiltLight : SensorEventListener {
    private const val STEP_DEGREES = 3f
    private const val FRAME_MS = 40L

    @Volatile var x = MochiGlassInput.LIGHT_X
        private set
    @Volatile var y = MochiGlassInput.LIGHT_Y
        private set
    private var manager: SensorManager? = null
    private var smooth = GlassTilt.BASE_DEGREES
    private var shown = GlassTilt.BASE_DEGREES
    private var lastFrame = 0L
    private var unavailable = false
    private var rotation = Surface.ROTATION_0

    /** Called while the shade draws glass. Cheap when the sensor is already running. */
    fun request(host: View) {
        rotation = host.display?.rotation ?: Surface.ROTATION_0
        if (manager != null || unavailable) return
        val context = host.context
        val sensors = (context.applicationContext ?: context).getSystemService(SensorManager::class.java)
        val sensor = sensors?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val started = sensor != null &&
            sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI, Handler(Looper.getMainLooper()))
        if (!started) {
            unavailable = true
            ModuleDebugLog.w("GlassSoundbar", "No tilt sensor for the glass light")
            return
        }
        manager = sensors
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!NativeSystemUiGlass.isShadeBackdropShown()) {
            manager?.unregisterListener(this)
            manager = null
            return
        }
        smooth += (GlassTilt.angle(event.values[0], event.values[1], rotation) - smooth) * 0.25f
        val now = SystemClock.uptimeMillis()
        if (abs(smooth - shown) < STEP_DEGREES || now - lastFrame < FRAME_MS) return
        lastFrame = now
        shown = smooth
        val radians = shown * PI.toFloat() / 180f
        x = cos(radians)
        y = sin(radians)
        MochiGlassEngine.invalidateShown()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

internal object GlassTilt {
    /** Up and to the left, where the light sits without this effect. */
    const val BASE_DEGREES = 236.31f

    /**
     * [deviceX] and [deviceY] are gravity along the device, which stays put when the screen turns to landscape.
     * Rolling moves the light most, tipping a little.
     */
    fun angle(deviceX: Float, deviceY: Float, rotation: Int = 0): Float {
        val (gx, gy) = when (rotation) {
            1 -> -deviceY to deviceX
            2 -> -deviceX to -deviceY
            3 -> deviceY to -deviceX
            else -> deviceX to deviceY
        }
        return BASE_DEGREES + (gx * 9f).coerceIn(-65f, 65f) + ((gy - 6.5f) * 5f).coerceIn(-25f, 25f)
    }
}
