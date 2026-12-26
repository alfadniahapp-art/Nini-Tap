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
import android.app.DownloadManager
import android.webkit.MimeTypeMap
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.*
import android.provider.DocumentsContract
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
        button("إعادة الاتصال", Color.TRANSPARENT, purple) { reconnect() }
        button("تحديد مكان الحفظ", Color.TRANSPARENT, purple) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 3)
        }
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

    private fun reconnect() {
        client.stopAllEndpoints(); client.stopAdvertising(); client.stopDiscovery()
        names.clear(); group.clear(); peerBump.clear(); offered.clear(); allowed.clear()
        showGroup()
        status.text = "جارٍ إعادة الاتصال..."
        circle.postDelayed({ start() }, 1000)
    }

    private fun createTarget(name: String): Uri {
        val saved = getSharedPreferences("settings", MODE_PRIVATE).getString("folder", null)
        if (saved != null) {
            try {
                val tree = Uri.parse(saved)
                val dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                val doc = DocumentsContract.createDocument(contentResolver, dir, "application/octet-stream", name)
                if (doc != null) return doc
            } catch (e: Exception) {
                runOnUiThread { toast("تعذر الحفظ في المجلد المختار، سيُحفظ في التنزيلات") }
            }
        }
        val values = ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, name) }
        return contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
    }

    private fun showSaved(target: Uri, name: String) {
        if (isFinishing) return
        AlertDialog.Builder(this).setTitle("تم الاستلام")
            .setMessage(name)
            .setPositiveButton("فتح الملف") { _, _ ->
                val ext = name.substringAfterLast('.', "").lowercase()
                val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
                open(Intent(Intent.ACTION_VIEW).setDataAndType(target, type))
            }
            .setNeutralButton("فتح مكان الحفظ") { _, _ -> openFolder(target) }
            .setNegativeButton("إغلاق", null).show()
    }

    private fun openFolder(target: Uri) {
        val saved = getSharedPreferences("settings", MODE_PRIVATE).getString("folder", null)
        if (target.authority == "media" || saved == null) {
            open(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
            return
        }
        val tree = Uri.parse(saved)
        val dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        open(Intent(Intent.ACTION_VIEW).setDataAndType(dir, DocumentsContract.Document.MIME_TYPE_DIR))
    }

    private fun open(intent: Intent) {
        try {
            startActivity(intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Exception) {
            toast("لا يوجد تطبيق لفتحه، ابحث عنه في مدير الملفات")
        }
    }
