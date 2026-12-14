package com.example.deviceagent

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Base64
import androidx.core.app.NotificationCompat
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import java.io.ByteArrayOutputStream

class ScreenStreamService : Service() {

    private val dbUrl = "https://chjejsj-default-rtdb.firebaseio.com/"
    private val deviceId = "device_01"

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null

    private var resultCode: Int = 0
    private var projectionData: Intent? = null
    private var isStreaming = false
    private var lastFrameSentAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundServiceNotification()
        workerThread = HandlerThread("ScreenCaptureThread").apply { start() }
        workerHandler = Handler(workerThread!!.looper)
        listenForScreenCommand()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra("DATA_INTENT", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("DATA_INTENT")
        }

        if (code == Activity.RESULT_OK && data != null) {
            resultCode = code
            projectionData = data
        }
        return START_STICKY
    }

    private fun listenForScreenCommand() {
        val cmdRef = FirebaseDatabase.getInstance(dbUrl)
            .getReference("devices/$deviceId/command/screen")

        cmdRef.addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val cmd = snapshot.getValue(String::class.java) ?: return
                if (cmd == "START_SCREEN") {
                    startScreenProjection()
                } else if (cmd == "STOP_SCREEN") {
                    stopScreenProjection()
                }
            }

            override fun onCancelled(error: DatabaseError) {}
        })
    }

    private fun startScreenProjection() {
        if (isStreaming) return
        val data = projectionData ?: return
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mpm.getMediaProjection(resultCode, data)

        val metrics = resources.displayMetrics
        val width = metrics.widthPixels / 2
        val height = metrics.heightPixels / 2
        val density = metrics.densityDpi

        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader?.setOnImageAvailableListener({ reader ->
            val now = System.currentTimeMillis()
            // প্রতি ~400ms পর একটি ফ্রেম পাঠাবে (ব্যাটারি ও নেটওয়ার্ক বাঁচাতে)
            if (!isStreaming || now - lastFrameSentAt < 400) {
                reader.acquireLatestImage()?.close()
                return@setOnImageAvailableListener
            }
            lastFrameSentAt = now

            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val plane = image.planes[0]
                val rowStride = plane.rowStride
                val pixelStride = plane.pixelStride
                val rowPadding = rowStride - pixelStride * width

                val bitmap = Bitmap.createBitmap(
                    width + rowPadding / pixelStride,
                    height,
                    Bitmap.Config.ARGB_8888
                )
                bitmap.copyPixelsFromBuffer(plane.buffer)
                val cropped = Bitmap.createBitmap(bitmap, 0, 0, width, height)

                val out = ByteArrayOutputStream()
                cropped.compress(Bitmap.CompressFormat.JPEG, 45, out)
                val base64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                val dataUrl = "data:image/jpeg;base64,$base64"

                FirebaseDatabase.getInstance(dbUrl)
                    .getReference("devices/$deviceId/liveFrame")
                    .setValue(dataUrl)

                cropped.recycle()
                bitmap.recycle()
            } finally {
                image.close()
            }
        }, workerHandler)

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "DeviceScreenCapture",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            workerHandler
        )
        isStreaming = true
    }

    private fun stopScreenProjection() {
        isStreaming = false
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        mediaProjection?.stop()
        mediaProjection = null

        FirebaseDatabase.getInstance(dbUrl)
            .getReference("devices/$deviceId/liveFrame")
            .setValue("")
    }

    private fun startForegroundServiceNotification() {
        val channelId = "agent_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Device Agent Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Device Service Active")
            .setContentText("Background service running")
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .build()

        startForeground(101, notification)
    }

    override fun onDestroy() {
        stopScreenProjection()
        workerThread?.quitSafely()
        super.onDestroy()
    }
}
