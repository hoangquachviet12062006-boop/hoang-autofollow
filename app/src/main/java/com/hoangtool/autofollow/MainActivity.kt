package com.hoangtool.autofollow

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var workerJob: Job? = null

    private lateinit var tvStatus: TextView
    private lateinit var tvLog: TextView
    private lateinit var etX: EditText
    private lateinit var etY: EditText
    private lateinit var etDelaySec: EditText
    private lateinit var etLoops: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 48, 40, 40)
        }

        tvStatus = TextView(this).apply {
            textSize = 16f
            setPadding(0, 0, 0, 20)
        }

        val btnOpenAcc = Button(this).apply {
            text = "1. Mở cài đặt Trợ năng (Accessibility)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        etX = EditText(this).apply {
            hint = "Tọa độ X nút Follow (VD: 244)"
            setText("244")
        }
        etY = EditText(this).apply {
            hint = "Tọa độ Y nút Follow (VD: 720)"
            setText("720")
        }
        etDelaySec = EditText(this).apply {
            hint = "Chờ mở trang trước khi tap (giây, VD: 4)"
            setText("4")
        }
        etLoops = EditText(this).apply {
            hint = "Số lượt chạy (VD: 10)"
            setText("10")
        }

        val btnStart = Button(this).apply {
            text = "2. Bắt đầu chạy Tool"
            setOnClickListener { startToolLoop() }
        }

        val btnStop = Button(this).apply {
            text = "Dừng Tool"
            setOnClickListener { stopToolLoop() }
        }

        tvLog = TextView(this).apply {
            textSize = 13f
            setPadding(0, 24, 0, 0)
        }

        val logScroll = ScrollView(this).apply {
            addView(tvLog)
        }

        root.addView(tvStatus)
        root.addView(btnOpenAcc)
        root.addView(etX)
        root.addView(etY)
        root.addView(etDelaySec)
        root.addView(etLoops)
        root.addView(btnStart)
        root.addView(btnStop)
        root.addView(logScroll)

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refreshServiceStatus()
    }

    private fun refreshServiceStatus() {
        val active = FollowAccessibilityService.isRunning()
        tvStatus.text = if (active) {
            "Trạng thái Accessibility: ĐÃ BẬT ✓"
        } else {
            "Trạng thái Accessibility: CHƯA BẬT (Bấm nút 1 để bật)"
        }
    }

    private fun log(msg: String) {
        tvLog.append("$msg\n")
    }

    private fun startToolLoop() {
        val service = FollowAccessibilityService.instance
        if (service == null) {
            log("[!] Bạn chưa bật quyền Trợ năng cho app.")
            return
        }
        if (workerJob?.isActive == true) {
            log("[*] Tool đang chạy rồi.")
            return
        }

        val x = etX.text.toString().trim().toFloatOrNull() ?: 244f
        val y = etY.text.toString().trim().toFloatOrNull() ?: 720f
        val waitMs = ((etDelaySec.text.toString().trim().toDoubleOrNull() ?: 4.0) * 1000).toLong()
        val totalLoops = etLoops.text.toString().trim().toIntOrNull() ?: 10

        tvLog.text = ""
        log("[*] Bắt đầu chạy $totalLoops lượt | Tọa độ ($x, $y)")

        workerJob = scope.launch {
            for (i in 1..totalLoops) {
                if (!isActive) break
                val currentService = FollowAccessibilityService.instance
                if (currentService == null) {
                    log("[!] Dịch vụ Trợ năng vừa bị tắt! Dừng tool.")
                    break
                }

                log("\n--- Lượt $i/$totalLoops ---")
                val targetUrl = withContext(Dispatchers.IO) { fetchNextTask() }
                if (targetUrl.isNullOrBlank()) {
                    log("[!] Không lấy được link nhiệm vụ, nghỉ 3s...")
                    delay(3000)
                    continue
                }

                log("[*] Mở link: $targetUrl")
                openTargetUrl(targetUrl)

                delay(waitMs)
                val tapped = currentService.tapAt(x, y)
                log(if (tapped) "[✓] Đã chạm ($x, $y)" else "[!] Chạm thất bại")

                delay(1500)
                val submitted = withContext(Dispatchers.IO) { submitTaskResult(targetUrl) }
                log(if (submitted) "[✓] Đã xác nhận nhiệm vụ" else "[!] Lỗi xác nhận nhiệm vụ")

                delay(1500)
            }
            log("\n[✓] Hoàn tất vòng chạy.")
        }
    }

    private fun stopToolLoop() {
        workerJob?.cancel()
        log("[!] Đã dừng tool.")
    }

    private fun openTargetUrl(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            log("[!] Không mở được link: ${e.message}")
        }
    }

    private fun fetchNextTask(): String? {
        return "https://www.tiktok.com/@tiktok"
    }

    private fun submitTaskResult(taskUrl: String): Boolean {
        return true
    }
}
