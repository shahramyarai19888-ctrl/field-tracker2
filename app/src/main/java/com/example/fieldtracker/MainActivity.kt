package com.example.fieldtracker

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

const val FIELD = 400          // طول و عرض زمین به متر
const val HALF = FIELD / 2     // نقطه شروع (جای تو) وسط زمین است

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    Surface(Modifier.fillMaxSize()) { FieldScreen() }
                }
            }
        }
    }
}

/** تبدیل مختصات GPS به متر نسبت به نقطه شروع: (شرق, شمال) */
fun toLocal(origin: Location, p: Location): Pair<Double, Double> {
    val r = 6371000.0
    val dLat = Math.toRadians(p.latitude - origin.latitude)
    val dLon = Math.toRadians(p.longitude - origin.longitude)
    return Pair(dLon * r * cos(Math.toRadians(origin.latitude)), dLat * r)
}

@SuppressLint("MissingPermission")
@Composable
fun FieldScreen() {
    val context = LocalContext.current

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { res -> hasPermission = res[Manifest.permission.ACCESS_FINE_LOCATION] == true }

    LaunchedEffect(Unit) {
        if (!hasPermission) launcher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    var current by remember { mutableStateOf<Location?>(null) }
    var heading by remember { mutableStateOf(0f) }
    var origin by remember { mutableStateOf<Location?>(null) }
    var target by remember { mutableStateOf<Pair<Double, Double>?>(null) }

    var eastText by remember { mutableStateOf("") }
    var northText by remember { mutableStateOf("") }
    var isEast by remember { mutableStateOf(true) }
    var isNorth by remember { mutableStateOf(true) }
    var msg by remember { mutableStateOf("") }

    // GPS و قطب‌نما
    DisposableEffect(hasPermission) {
        if (!hasPermission) return@DisposableEffect onDispose { }

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val locListener = object : LocationListener {
            override fun onLocationChanged(location: Location) { current = location }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, locListener)
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { current = it }
        } catch (e: SecurityException) { }

        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val rot = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val sensorListener = object : SensorEventListener {
            val r = FloatArray(9)
            val o = FloatArray(3)
            override fun onSensorChanged(e: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(r, e.values)
                SensorManager.getOrientation(r, o)
                var az = Math.toDegrees(o[0].toDouble()).toFloat()
                val loc = current
                if (loc != null) {
                    az += GeomagneticField(
                        loc.latitude.toFloat(), loc.longitude.toFloat(),
                        loc.altitude.toFloat(), System.currentTimeMillis()
                    ).declination
                }
                heading = (az + 360f) % 360f
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        if (rot != null) sm.registerListener(sensorListener, rot, SensorManager.SENSOR_DELAY_UI)

        onDispose {
            lm.removeUpdates(locListener)
            sm.unregisterListener(sensorListener)
        }
    }

    // محاسبات
    val cur = current
    val org = origin
    val me: Pair<Double, Double>? = if (cur != null && org != null) toLocal(org, cur) else null
    val tgt = target
    val dist: Double? = if (me != null && tgt != null) hypot(tgt.first - me.first, tgt.second - me.second) else null
    val bearing: Double? = if (me != null && tgt != null)
        (Math.toDegrees(atan2(tgt.first - me.first, tgt.second - me.second)) + 360) % 360 else null

    fun applyTarget() {
        val e = eastText.replace(',', '.').toDoubleOrNull()
        val n = northText.replace(',', '.').toDoubleOrNull()
        if (e == null || n == null) { msg = "هر دو فاصله را به عدد وارد کن"; return }
        val ee = if (isEast) e else -e
        val nn = if (isNorth) n else -n
        if (abs(ee) > HALF || abs(nn) > HALF) { msg = "فاصله باید حداکثر $HALF متر باشد"; return }
        target = Pair(ee, nn)
        msg = ""
    }

    Column(Modifier.fillMaxSize().padding(8.dp)) {
        // وضعیت
        val status = when {
            !hasPermission -> "اجازه‌ی مکان داده نشده است"
            cur == null -> "در انتظار سیگنال GPS... (بیرون از ساختمان باش)"
            else -> "دقت GPS: حدود ${"%.1f".format(cur.accuracy)} متر"
        }
        Text(status, style = MaterialTheme.typography.bodyMedium)
        if (org == null) {
            Text("اول جایی که ایستاده‌ای «ثبت نقطه شروع» را بزن.", color = Color(0xFFB00020))
        }

        FieldMap(
            me = me,
            target = tgt,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 6.dp),
            onPick = { e, n ->
                target = Pair(e, n)
                msg = ""
            }
        )

        // راهنما
        if (dist != null && bearing != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Arrow(angle = (bearing - heading).toFloat(), modifier = Modifier.size(80.dp))
                Spacer(Modifier.width(12.dp))
                Column {
                    if (dist <= 1.0) {
                        Text("به نقطه رسیدی ✅", style = MaterialTheme.typography.titleLarge)
                    } else {
                        Text("فاصله تا هدف: ${"%.1f".format(dist)} متر", style = MaterialTheme.typography.titleMedium)
                    }
                    Text("جهت: ${"%.0f".format(bearing)}° از شمال", style = MaterialTheme.typography.bodySmall)
                    Text("(گوشی را افقی نگه دار)", style = MaterialTheme.typography.bodySmall)
                }
            }
        } else if (tgt != null) {
            Text("هدف: ${"%.1f".format(tgt.first)} متر شرق، ${"%.1f".format(tgt.second)} متر شمال از نقطه شروع")
        }

        if (msg.isNotEmpty()) Text(msg, color = Color(0xFFB00020))

        // ورودی فاصله
        Row(verticalAlignment = Alignment.CenterVertically) {
            Choice("شرق", isEast) { isEast = true }
            Spacer(Modifier.width(4.dp))
            Choice("غرب", !isEast) { isEast = false }
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(
                value = eastText, onValueChange = { eastText = it },
                label = { Text("متر") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f)
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Choice("شمال", isNorth) { isNorth = true }
            Spacer(Modifier.width(4.dp))
            Choice("جنوب", !isNorth) { isNorth = false }
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(
                value = northText, onValueChange = { northText = it },
                label = { Text("متر") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f)
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = {
                if (current == null) msg = "GPS هنوز آماده نیست"
                else { origin = current; msg = "" }
            }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) { Text("ثبت نقطه شروع") }
            Button(onClick = { applyTarget() },
                modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) { Text("نمایش نقطه قرمز") }
            OutlinedButton(onClick = { target = null; eastText = ""; northText = "" },
                modifier = Modifier.weight(0.7f), contentPadding = PaddingValues(4.dp)) { Text("پاک") }
        }
    }
}

@Composable
fun Choice(text: String, selected: Boolean, onClick: () -> Unit) {
    val pad = PaddingValues(horizontal = 12.dp)
    if (selected) Button(onClick = onClick, contentPadding = pad) { Text(text) }
    else OutlinedButton(onClick = onClick, contentPadding = pad) { Text(text) }
}

@Composable
fun Arrow(angle: Float, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        rotate(angle) {
            val w = size.width
            val h = size.height
            val path = Path().apply {
                moveTo(w * 0.5f, h * 0.05f)
                lineTo(w * 0.85f, h * 0.55f)
                lineTo(w * 0.62f, h * 0.55f)
                lineTo(w * 0.62f, h * 0.95f)
                lineTo(w * 0.38f, h * 0.95f)
                lineTo(w * 0.38f, h * 0.55f)
                lineTo(w * 0.15f, h * 0.55f)
                close()
            }
            drawPath(path, Color(0xFFD32F2F))
        }
    }
}

/**
 * نقشه‌ی زمین ۴۰۰×۴۰۰ متری. هر خانه ۱ متر مربع.
 * با دو انگشت زوم کن؛ با یک انگشت جابه‌جا کن؛ روی یک خانه ضربه بزن تا هدف شود.
 */
@Composable
fun FieldMap(
    me: Pair<Double, Double>?,
    target: Pair<Double, Double>?,
    modifier: Modifier = Modifier,
    onPick: (Double, Double) -> Unit
) {
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember { mutableStateOf(0f) }          // پیکسل بر متر
    var pan by remember { mutableStateOf(Offset.Zero) }
    val pick by rememberUpdatedState(onPick)

    fun minScale(): Float =
        if (canvasSize.width > 0) minOf(canvasSize.width, canvasSize.height) / (FIELD + 10f) else 1f
    fun curScale(): Float = max(scale, minScale())

    Canvas(
        modifier = modifier
            .background(Color(0xFFDDDDDD))
            .pointerInput(Unit) {
                detectTransformGestures { centroid, panChange, zoom, _ ->
                    val old = curScale()
                    val new = (old * zoom).coerceIn(minScale(), 80f)
                    val c = Offset(canvasSize.width / 2f, canvasSize.height / 2f)
                    val np = centroid + panChange - c - (centroid - c - pan) * (new / old)
                    val lim = HALF * new
                    pan = Offset(np.x.coerceIn(-lim, lim), np.y.coerceIn(-lim, lim))
                    scale = new
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { p ->
                    val s = curScale()
                    val c = Offset(canvasSize.width / 2f, canvasSize.height / 2f)
                    val e = (p.x - c.x - pan.x) / s
                    val n = -(p.y - c.y - pan.y) / s
                    if (abs(e) <= HALF && abs(n) <= HALF) {
                        pick(floor(e).toDouble() + 0.5, floor(n).toDouble() + 0.5)
                    }
                }
            }
    ) {
        canvasSize = IntSize(size.width.toInt(), size.height.toInt())
        val s = curScale()
        val cx = size.width / 2f
        val cy = size.height / 2f
        fun sx(e: Double) = cx + pan.x + (e * s).toFloat()
        fun sy(n: Double) = cy + pan.y - (n * s).toFloat()

        // زمین
        drawRect(
            Color(0xFFEFF7EA),
            topLeft = Offset(sx(-HALF.toDouble()), sy(HALF.toDouble())),
            size = Size(FIELD * s, FIELD * s)
        )

        // خطوط شبکه (هرچه زوم بیشتر، ریزتر تا خانه‌های ۱ متری)
        val step = listOf(1, 5, 10, 25, 50).firstOrNull { it * s >= 14f } ?: 50
        val top = sy(HALF.toDouble())
        val bottom = sy(-HALF.toDouble())
        val left = sx(-HALF.toDouble())
        val right = sx(HALF.toDouble())
        for (k in -HALF..HALF) {
            if (k % step != 0) continue
            val major = k % 50 == 0
            val col = if (major) Color(0xFF6D8B6D) else Color(0xFFB5C9B5)
            val w = if (major) 2.5f else 1f
            val x = sx(k.toDouble())
            if (x in -10f..size.width + 10f)
                drawLine(col, Offset(x, top), Offset(x, bottom), strokeWidth = w)
            val y = sy(k.toDouble())
            if (y in -10f..size.height + 10f)
                drawLine(col, Offset(left, y), Offset(right, y), strokeWidth = w)
        }
        // کادر زمین
        drawRect(Color.Black, Offset(left, top), Size(FIELD * s, FIELD * s), style = Stroke(4f))

        // نقطه شروع
        drawCircle(Color.Black, 6f, Offset(sx(0.0), sy(0.0)))

        // خانه‌ی هدف + نقطه قرمز
        if (target != null) {
            val ce = floor(target.first)
            val cn = floor(target.second)
            if (s >= 4f) {
                drawRect(
                    Color(0x66FF0000),
                    topLeft = Offset(sx(ce), sy(cn + 1)),
                    size = Size(s, s)
                )
            }
            val tp = Offset(sx(target.first), sy(target.second))
            if (me != null) {
                drawLine(
                    Color(0xFFD32F2F), Offset(sx(me.first), sy(me.second)), tp,
                    strokeWidth = 3f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 12f))
                )
            }
            drawCircle(Color.White, 15f, tp)
            drawCircle(Color.Red, 11f, tp)
        }

        // موقعیت تو
        if (me != null) {
            val mp = Offset(sx(me.first), sy(me.second))
            drawCircle(Color.White, 15f, mp)
            drawCircle(Color(0xFF1976D2), 11f, mp)
        }
    }
}
