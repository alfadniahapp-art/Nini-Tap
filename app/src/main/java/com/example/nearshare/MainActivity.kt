package com.example.nearshare

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.View
import android.widget.*
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import kotlin.math.sqrt

class MainActivity : Activity(), SensorEventListener {
    private val service = "com.example.nearshare"
    private val myName = Build.MODEL + "-" + (1000..9999).random()
    private val client by lazy { Nearby.getConnectionsClient(this) }
    private val names = HashMap<String, String>()      // المتصلون
    private val peerBump = HashMap<String, Long>()
    private val group = LinkedHashSet<String>()        // من صدمتهم
    private val offered = HashSet<String>()            // ينتظرون ردهم
    private val allowed = HashSet<String>()            // قبلت منهم
    private val fileNames = HashMap<Long, String>()
    private val incoming = HashMap<Long, Payload>()
    private var myBump = 0L
    private var file: Uri? = null
    private val IDLE = "المس هاتف صديقك"
    private lateinit var circle: TextView
    private lateinit var status: TextView
    private lateinit var members: TextView
    private lateinit var bar: ProgressBar

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val purple = Color.parseColor("#6C3BD1")
        val yellow = Color.parseColor("#FFD43B")
        window.statusBarColor = purple
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(48, 48, 48, 48)
            setBackgroundColor(Color.parseColor("#F6F3FF"))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        fun shape(color: Int, round: Float) = GradientDrawable().apply { setColor(color); cornerRadius = round }
        fun text(size: Float) = TextView(this).apply {
            textSize = size; gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#2B1B52")); setPadding(0, 20, 0, 20)
        }
        fun button(label: String, back: Int, front: Int, action: () -> Unit) =
            box.addView(Button(this).apply {
                text = label; textSize = 18f; setTextColor(front)
                background = shape(back, 60f); setOnClickListener { action() }
            }, LinearLayout.LayoutParams(-1, 150).apply { topMargin = 24 })

        box.addView(text(30f).apply { text = "Nini Tap"; setTypeface(null, Typeface.BOLD) })
        status = text(14f); box.addView(status)
        circle = text(24f).apply {
            text = IDLE; setTextColor(Color.WHITE); background = shape(purple, 400f)
        }
        box.addView(circle, LinearLayout.LayoutParams(560, 560).apply { topMargin = 32; bottomMargin = 32 })
        ObjectAnimator.ofPropertyValuesHolder(circle,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.07f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.07f)).apply {
            duration = 900; repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE; start()
        }
        members = text(18f); box.addView(members)
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.progressTintList = ColorStateList.valueOf(purple)
        box.addView(bar, LinearLayout.LayoutParams(-1, -2))
        button("اختر ملفاً", yellow, Color.BLACK) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 1)
        }
        button("أرسل للجميع", purple, Color.WHITE) { sendOffers() }
        button("إفراغ المجموعة", Color.TRANSPARENT, purple) { group.clear(); showGroup() }
        button("عن التطبيق", Color.TRANSPARENT, purple) {
            AlertDialog.Builder(this).setTitle("عن التطبيق")
                .setMessage("Nini Tap\nالمطور: Abu Almulla\nواتساب: \u200E+249922008009\nالبريد: abualmullasudan@gmail.com")
                .setPositiveButton("إغلاق", null).show()
        }
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(box) })
        showGroup()

        val needed = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) needed += listOf(Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        if (Build.VERSION.SDK_INT >= 33) needed += Manifest.permission.NEARBY_WIFI_DEVICES
        if (needed.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) start()
        else requestPermissions(needed.toTypedArray(), 2)
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        if (r.isNotEmpty() && r.all { it == PackageManager.PERMISSION_GRANTED }) start()
        else status.text = "يجب السماح بكل الأذونات ثم إعادة فتح التطبيق"
    }

    private fun start() {
        status.text = "أنت: $myName"
        val strategy = Strategy.P2P_CLUSTER
        client.startAdvertising(myName, service, connection,
            AdvertisingOptions.Builder().setStrategy(strategy).build())
            .addOnFailureListener { toast("تعذر الإعلان: ${it.message}") }
        client.startDiscovery(service, discovery,
            DiscoveryOptions.Builder().setStrategy(strategy).build())
            .addOnFailureListener { toast("تعذر البحث: ${it.message}") }
    }

    private val discovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(id: String, info: DiscoveredEndpointInfo) {
            // طرف واحد فقط يطلب الاتصال
            if (myName < info.endpointName) client.requestConnection(myName, id, connection)
        }
        override fun onEndpointLost(id: String) {}
    }

    private val connection = object : ConnectionLifecycleCallback() {
        private val pending = HashMap<String, String>()
        override fun onConnectionInitiated(id: String, info: ConnectionInfo) {
            pending[id] = info.endpointName
            client.acceptConnection(id, payloads)
        }
        override fun onConnectionResult(id: String, result: ConnectionResolution) {
            if (result.status.isSuccess) names[id] = pending[id] ?: id
            showGroup()
        }
        override fun onDisconnected(id: String) {
            names.remove(id); group.remove(id); allowed.remove(id); showGroup()
        }
    }

    private fun send(id: String, msg: String) =
        client.sendPayload(id, Payload.fromBytes(msg.toByteArray()))

    private fun showGroup() {
        members.text = "هواتف قريبة: ${names.size}\nالمجموعة: " +
            (group.mapNotNull { names[it] }.joinToString("  ") { "🟣 $it" }.ifEmpty { "لا أحد بعد" })
    }

    private fun checkBump(id: String) {
        val other = peerBump[id] ?: return
        if (kotlin.math.abs(other - myBump) < 1200 && group.add(id)) {
            (getSystemService(VIBRATOR_SERVICE) as Vibrator).vibrate(
                VibrationEffect.createOneShot(150, VibrationEffect.DEFAULT_AMPLITUDE))
            showGroup()
        }
    }

    private fun fileName(uri: Uri): String =
        contentResolver.query(uri, null, null, null, null)?.use {
            if (it.moveToFirst()) it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
        } ?: "file"

    private fun sendOffers() {
        val uri = file ?: return toast("اختر ملفاً أولاً")
        if (group.isEmpty()) return toast("المجموعة فارغة")
        group.forEach { offered.add(it); send(it, "O|" + fileName(uri)) }
    }

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, payload: Payload) {
            if (payload.type == Payload.Type.FILE) {
                if (id in allowed) incoming[payload.id] = payload
                else client.cancelPayload(payload.id)
                return
            }
            val m = String(payload.asBytes() ?: return).split("|", limit = 3)
            when (m[0]) {
                "B" -> { peerBump[id] = SystemClock.elapsedRealtime(); checkBump(id) }
                "O" -> AlertDialog.Builder(this@MainActivity)
                    .setMessage("${names[id]} يريد إرسال: ${m[1]}")
                    .setPositiveButton("قبول") { _, _ -> allowed.add(id); send(id, "Y") }
                    .setNegativeButton("رفض", null).show()
                "Y" -> {
                    val uri = file ?: return
                    if (!offered.remove(id)) return
                    val p = Payload.fromFile(contentResolver.openFileDescriptor(uri, "r") ?: return)
                    send(id, "N|${p.id}|${fileName(uri)}")
                    client.sendPayload(id, p)
                }
                "N" -> fileNames[m[1].toLong()] = m[2]
            }
        }
        override fun onPayloadTransferUpdate(id: String, u: PayloadTransferUpdate) {
            if (u.totalBytes > 0) bar.progress = (u.bytesTransferred * 100 / u.totalBytes).toInt()
            if (u.status == PayloadTransferUpdate.Status.SUCCESS) {
                val p = incoming.remove(u.payloadId) ?: return
                save(p, fileNames.remove(u.payloadId) ?: "file")
            } else if (u.status == PayloadTransferUpdate.Status.FAILURE) toast("فشل النقل")
        }
    }

    private fun save(p: Payload, name: String) {
        val source = p.asFile()?.asUri() ?: return
        Thread {
            try {
                val values = ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, name) }
                val target = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
                contentResolver.openInputStream(source)!!.use { input ->
                    contentResolver.openOutputStream(target)!!.use { input.copyTo(it) }
                }
                runOnUiThread {
                    toast("حُفظ في التنزيلات: $name")
                    circle.text = "✓ وصل"
                    circle.postDelayed({ circle.text = IDLE }, 2500)
                    (getSystemService(VIBRATOR_SERVICE) as Vibrator).vibrate(
                        VibrationEffect.createOneShot(300, VibrationEffect.DEFAULT_AMPLITUDE))
                }
                contentResolver.delete(source, null, null)
            } catch (e: Exception) {
                runOnUiThread { toast("خطأ في الحفظ: ${e.message}") }
            }
        }.start()
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (code == 1 && result == RESULT_OK) {
            file = data?.data
                        file?.let { status.text = "الملف: " + fileName(it) }
        }
    }

    private val sensors by lazy { getSystemService(SENSOR_SERVICE) as SensorManager }
    override fun onResume() {
        super.onResume()
        sensors.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)?.let {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }
    override fun onPause() { super.onPause(); sensors.unregisterListener(this) }
    override fun onSensorChanged(e: SensorEvent) {
        val (x, y, z) = e.values
        val now = SystemClock.elapsedRealtime()
        if (sqrt(x * x + y * y + z * z) > 6 && now - myBump > 1500) {
            myBump = now
            names.keys.toList().forEach { send(it, "B"); checkBump(it) }
        }
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    override fun onDestroy() {
        client.stopAllEndpoints(); client.stopAdvertising(); client.stopDiscovery()
        super.onDestroy()
    }
}
