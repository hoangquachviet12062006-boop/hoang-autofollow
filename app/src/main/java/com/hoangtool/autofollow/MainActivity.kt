package com.hoangtool.autofollow

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.method.ScrollingMovementMethod
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.hoangtool.autofollow.databinding.ActivityMainBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

data class TikTokAccountItem(
    val name: String,
    val accountId: String,
    val status: String
) {
    override fun toString(): String = "$name (ID: $accountId • $status)"
}

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var runnerJob: Job? = null

    private val tiktokAccounts = mutableListOf<TikTokAccountItem>()
    private var currentCoin: Long? = null
    private var sessionEarned: Long = 0L

    private var isKeyVerified: Boolean = false
    private var keyExpiresAt: Long = 0L
    private var remoteGetKeyUrl: String = ""
    private var maintenanceMode: Boolean = false
    private var maintenanceMsg: String = "Hệ thống đang bảo trì."

    companion object {
        private const val PREFS_NAME = "hoang_f4f_prefs"
        private const val KEY_TOKEN = "f4f_token"
        private const val KEY_X_SIGN = "f4f_x_sign"
        private const val KEY_TAP_X = "tap_x"
        private const val KEY_TAP_Y = "tap_y"
        private const val KEY_DELAY = "delay_sec"
        private const val KEY_LOOPS = "loops"
        private const val KEY_TASK_MODE = "task_mode"
        private const val KEY_MANUAL_UID = "manual_uid"
        private const val KEY_MANUAL_ACC_ID = "manual_acc_id"

        private const val KEY_SERVER_URL = "key_server_url"
        private const val KEY_LICENSE_KEY = "license_key"
        private const val KEY_VERIFIED = "key_verified"
        private const val KEY_EXPIRES_AT = "key_expires_at"
        private const val KEY_REMOTE_GETKEY_URL = "remote_getkey_url"
        private const val KEY_ANNOUNCEMENT = "remote_announcement"
        private const val KEY_MAINTENANCE = "remote_maintenance"
        private const val KEY_MAINTENANCE_MSG = "remote_maintenance_msg"

        private const val API_BASE = "https://api.follow4follow.net"
        private const val WEB_BASE = "https://follow4follow.net"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.tvLog.movementMethod = ScrollingMovementMethod()
        loadSavedSettings()
        updateAccessibilityBadge()
        refreshKeyUiState()

        binding.btnOpenAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.btnGetKey.setOnClickListener {
            saveSettings()
            val targetUrl = remoteGetKeyUrl.ifBlank {
                val base = binding.etServerUrl.text.toString().trim().trimEnd('/')
                if (base.isNotEmpty()) "$base/getkey" else ""
            }
            if (targetUrl.isEmpty()) {
                Toast.makeText(this, "Hãy nhập Key Server URL hoặc đồng bộ config trước", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure {
                Toast.makeText(this, "Không mở được link: ${it.message}", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnSyncConfig.setOnClickListener {
            saveSettings()
            val serverUrl = binding.etServerUrl.text.toString().trim().trimEnd('/')
            if (serverUrl.isEmpty()) {
                Toast.makeText(this, "Vui lòng nhập Key Server URL", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            syncRemoteConfig(serverUrl)
        }

        binding.btnVerifyKey.setOnClickListener {
            saveSettings()
            val serverUrl = binding.etServerUrl.text.toString().trim().trimEnd('/')
            val licenseKey = binding.etLicenseKey.text.toString().trim().uppercase()
            if (serverUrl.isEmpty() || licenseKey.isEmpty()) {
                Toast.makeText(this, "Nhập Key Server URL và Key trước", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            verifyKeyWithServer(serverUrl, licenseKey)
        }

        binding.btnLoadAccounts.setOnClickListener {
            val token = binding.etToken.text.toString().trim()
            if (token.isEmpty()) {
                Toast.makeText(this, "Vui lòng nhập Bearer Token trước", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            saveSettings()
            fetchProfileAndAccounts(token, binding.etXSign.text.toString().trim())
        }

        binding.btnStart.setOnClickListener {
            if (maintenanceMode) {
                Toast.makeText(this, maintenanceMsg, Toast.LENGTH_SHORT).show()
                appendLog("Bảo trì: $maintenanceMsg")
                return@setOnClickListener
            }
            if (!isKeyActive()) {
                isKeyVerified = false
                refreshKeyUiState()
                Toast.makeText(this, "Key chưa kích hoạt hoặc đã hết hạn", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (!FollowAccessibilityService.isRunning()) {
                Toast.makeText(this, "Hãy bật Accessibility Service trước", Toast.LENGTH_SHORT).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }
            startAutomation()
        }

        binding.btnStop.setOnClickListener {
            stopAutomation("Đã dừng tool theo yêu cầu.")
        }

        val serverUrl = binding.etServerUrl.text.toString().trim().trimEnd('/')
        if (serverUrl.isNotEmpty()) {
            syncRemoteConfig(serverUrl)
        }

        val savedToken = binding.etToken.text.toString().trim()
        if (savedToken.isNotEmpty()) {
            fetchProfileAndAccounts(savedToken, binding.etXSign.text.toString().trim())
        }
    }

    override fun onResume() {
        super.onResume()
        updateAccessibilityBadge()
        refreshKeyUiState()
    }

    override fun onDestroy() {
        runnerJob?.cancel()
        uiScope.cancel()
        super.onDestroy()
    }

    private private fun getAndroidDeviceId(): String {
        return Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown_device"
    }

    private fun isKeyActive(): Boolean {
        if (!isKeyVerified) return false
        val nowSec = System.currentTimeMillis() / 1000L
        return keyExpiresAt == 0L || nowSec <= keyExpiresAt
    }

    private fun refreshKeyUiState() {
        if (isKeyActive()) {
            val expText = if (keyExpiresAt == 0L) {
                "Vĩnh viễn"
            } else {
                SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(keyExpiresAt * 1000L))
            }
            binding.tvKeyStatus.text = "Trạng thái Key: ĐÃ KÍCH HOẠT ✓ (Hạn: $expText)"
            binding.tvKeyStatus.setTextColor(getColor(R.color.accent_mint))
        } else {
            binding.tvKeyStatus.text = "Trạng thái Key: Chưa kích hoạt hoặc đã hết hạn"
            binding.tvKeyStatus.setTextColor(getColor(R.color.accent_red))
        }
    }

    private fun applyRemoteConfigJson(cfg: JSONObject?) {
        if (cfg == null) return

        if (cfg.has("tap_x")) binding.etTapX.setText(cfg.optString("tap_x", binding.etTapX.text.toString()))
        if (cfg.has("tap_y")) binding.etTapY.setText(cfg.optString("tap_y", binding.etTapY.text.toString()))
        if (cfg.has("delay_sec")) binding.etDelay.setText(cfg.optString("delay_sec", binding.etDelay.text.toString()))
        if (cfg.has("loops")) binding.etLoops.setText(cfg.optString("loops", binding.etLoops.text.toString()))

        val gUrl = cfg.optString("getkey_url", "")
        if (gUrl.isNotBlank()) {
            remoteGetKeyUrl = gUrl
        }
        val ann = cfg.optString("announcement", "")
        if (ann.isNotBlank()) {
            binding.tvAnnouncement.text = ann
        }
        maintenanceMode = cfg.optBoolean("maintenance", false)
        maintenanceMsg = cfg.optString("maintenance_msg", "Hệ thống đang bảo trì.")

        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().apply {
            putString(KEY_TAP_X, binding.etTapX.text.toString().trim())
            putString(KEY_TAP_Y, binding.etTapY.text.toString().trim())
            putString(KEY_DELAY, binding.etDelay.text.toString().trim())
            putString(KEY_LOOPS, binding.etLoops.text.toString().trim())
            putString(KEY_REMOTE_GETKEY_URL, remoteGetKeyUrl)
            putString(KEY_ANNOUNCEMENT, binding.tvAnnouncement.text.toString())
            putBoolean(KEY_MAINTENANCE, maintenanceMode)
            putString(KEY_MAINTENANCE_MSG, maintenanceMsg)
            apply()
        }
    }

    private fun syncRemoteConfig(serverUrl: String) {
        appendLog("Đang đồng bộ cấu hình online từ $serverUrl/api/config ...")
        uiScope.launch {
            val (code, body) = httpRequest("GET", "$serverUrl/api/config", mapOf("Accept" to "application/json"))
            if (code == 200 && body != null && body.optBoolean("ok", false)) {
                applyRemoteConfigJson(body.optJSONObject("config"))
                appendLog("Đã cập nhật cấu hình online thành công.")
            } else {
                appendLog("Không tải được config online (${body?.optString("message") ?: "HTTP $code"}).")
            }
        }
    }

    private fun verifyKeyWithServer(serverUrl: String, licenseKey: String) {
        appendLog("Đang xác thực key $licenseKey ...")
        uiScope.launch {
            val payload = JSONObject().apply {
                put("key", licenseKey)
                put("device_id", getAndroidDeviceId())
            }.toString()

            val (code, body) = httpRequest(
                "POST",
                "$serverUrl/api/verify",
                mapOf("Accept" to "application/json", "Content-Type" to "application/json"),
                payload
            )

            val ok = code == 200 && body?.optBoolean("ok", false) == true
            if (ok && body != null) {
                isKeyVerified = true
                keyExpiresAt = body.optLong("expires_at", 0L)
                applyRemoteConfigJson(body.optJSONObject("config"))
                getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().apply {
                    putBoolean(KEY_VERIFIED, true)
                    putLong(KEY_EXPIRES_AT, keyExpiresAt)
                    putString(KEY_LICENSE_KEY, licenseKey)
                    putString(KEY_SERVER_URL, serverUrl)
                    apply()
                }
                refreshKeyUiState()
                appendLog("Kích hoạt key $licenseKey thành công!")
            } else {
                isKeyVerified = false
                getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_VERIFIED, false)
                    .apply()
                refreshKeyUiState()
                val msg = body?.optString("message") ?: "Key không hợp lệ"
                appendLog("Lỗi key: $msg")
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateAccessibilityBadge() {
        if (FollowAccessibilityService.isRunning()) {
            binding.tvAccessibilityStatus.text = "Trạng thái Accessibility: ĐÃ BẬT ✓ (Sẵn sàng tự động chạm)"
            binding.tvAccessibilityStatus.setTextColor(getColor(R.color.accent_mint))
        } else {
            binding.tvAccessibilityStatus.text = "Trạng thái Accessibility: CHƯA BẬT (Cần cấp quyền)"
            binding.tvAccessibilityStatus.setTextColor(getColor(R.color.accent_red))
        }
    }

    private fun loadSavedSettings() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        binding.etServerUrl.setText(prefs.getString(KEY_SERVER_URL, "http://127.0.0.1:5000"))
        binding.etLicenseKey.setText(prefs.getString(KEY_LICENSE_KEY, ""))
        isKeyVerified = prefs.getBoolean(KEY_VERIFIED, false)
        keyExpiresAt = prefs.getLong(KEY_EXPIRES_AT, 0L)
        remoteGetKeyUrl = prefs.getString(KEY_REMOTE_GETKEY_URL, "") ?: ""
        maintenanceMode = prefs.getBoolean(KEY_MAINTENANCE, false)
        maintenanceMsg = prefs.getString(KEY_MAINTENANCE_MSG, "Hệ thống đang bảo trì.") ?: "Hệ thống đang bảo trì."
        val savedAnn = prefs.getString(KEY_ANNOUNCEMENT, "")
        if (!savedAnn.isNullOrBlank()) {
            binding.tvAnnouncement.text = savedAnn
        }

        binding.etToken.setText(prefs.getString(KEY_TOKEN, ""))
        binding.etXSign.setText(prefs.getString(KEY_X_SIGN, ""))
        binding.etTapX.setText(prefs.getString(KEY_TAP_X, "244"))
        binding.etTapY.setText(prefs.getString(KEY_TAP_Y, "720"))
        binding.etDelay.setText(prefs.getString(KEY_DELAY, "5"))
        binding.etLoops.setText(prefs.getString(KEY_LOOPS, "10"))
        binding.etManualUid.setText(prefs.getString(KEY_MANUAL_UID, ""))
        binding.etManualAccountId.setText(prefs.getString(KEY_MANUAL_ACC_ID, ""))

        when (prefs.getString(KEY_TASK_MODE, "follow")) {
            "like" -> binding.rbLike.isChecked = true
            "all" -> binding.rbAll.isChecked = true
            else -> binding.rbFollow.isChecked = true
        }
    }

    private fun saveSettings() {
        val mode = when {
            binding.rbLike.isChecked -> "like"
            binding.rbAll.isChecked -> "all"
            else -> "follow"
        }
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().apply {
            putString(KEY_SERVER_URL, binding.etServerUrl.text.toString().trim().trimEnd('/'))
            putString(KEY_LICENSE_KEY, binding.etLicenseKey.text.toString().trim().uppercase())
            putString(KEY_TOKEN, binding.etToken.text.toString().trim())
            putString(KEY_X_SIGN, binding.etXSign.text.toString().trim())
            putString(KEY_TAP_X, binding.etTapX.text.toString().trim().ifEmpty { "244" })
            putString(KEY_TAP_Y, binding.etTapY.text.toString().trim().ifEmpty { "720" })
            putString(KEY_DELAY, binding.etDelay.text.toString().trim().ifEmpty { "5" })
            putString(KEY_LOOPS, binding.etLoops.text.toString().trim().ifEmpty { "10" })
            putString(KEY_MANUAL_UID, binding.etManualUid.text.toString().trim())
            putString(KEY_MANUAL_ACC_ID, binding.etManualAccountId.text.toString().trim())
            putString(KEY_TASK_MODE, mode)
            apply()
        }
    }

    private fun selectedTaskModes(): List<String> = when {
        binding.rbLike.isChecked -> listOf("like")
        binding.rbAll.isChecked -> listOf("follow", "like")
        else -> listOf("follow")
    }

    private fun formatCoin(value: Long?): String {
        if (value == null) return "N/A xu"
        val nf = NumberFormat.getNumberInstance(Locale.US)
        return "${nf.format(value)} xu"
    }

    private fun refreshCoinHeader() {
        binding.tvCoinBalance.text = formatCoin(currentCoin)
        binding.tvEarnedSession.text = "+${NumberFormat.getNumberInstance(Locale.US).format(sessionEarned)} xu"
    }

    private fun appendLog(line: String) {
        val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        binding.tvLog.append("[$timeStr] $line\n")
        val scrollAmount = binding.tvLog.layout?.let { layout ->
            val maxScroll = layout.getLineTop(binding.tvLog.lineCount) - binding.tvLog.height
            if (maxScroll > 0) maxScroll else 0
        } ?: 0
        binding.tvLog.scrollTo(0, scrollAmount)
    }

    private fun buildHeaders(token: String, xSign: String): Map<String, String> {
        val cleanToken = token.trim()
        val authValue = if (cleanToken.startsWith("Bearer ", ignoreCase = true)) {
            cleanToken
        } else {
            "Bearer $cleanToken"
        }
        val headers = linkedMapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Mobile Safari/537.36",
            "Accept" to "application/json",
            "Content-Type" to "application/json",
            "Authorization" to authValue,
            "Origin" to WEB_BASE,
            "Referer" to "$WEB_BASE/",
            "X-Ts" to (System.currentTimeMillis() / 1000L).toString()
        )
        if (xSign.isNotBlank()) {
            headers["X-Sign"] = xSign.trim()
        }
        return headers
    }

    private suspend fun httpRequest(
        method: String,
        urlStr: String,
        headers: Map<String, String>,
        jsonBody: String? = null
    ): Pair<Int, JSONObject?> = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val url = URL(urlStr)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 15000
                readTimeout = 15000
                doInput = true
                for ((k, v) in headers) {
                    setRequestProperty(k, v)
                }
                if (jsonBody != null && method == "POST") {
                    doOutput = true
                    OutputStreamWriter(outputStream, Charsets.UTF_8).use { writer ->
                        writer.write(jsonBody)
                        writer.flush()
                    }
                }
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else {
                ""
            }
            val parsed = runCatching { JSONObject(text) }.getOrNull()
                ?: JSONObject().put("message", text.ifBlank { "HTTP $code" })
            Pair(code, parsed)
        } catch (e: Exception) {
            Pair(-1, JSONObject().put("message", e.message ?: "Lỗi mạng"))
        } finally {
            conn?.disconnect()
        }
    }

    private fun fetchProfileAndAccounts(token: String, xSign: String) {
        val headers = buildHeaders(token, xSign)
        appendLog("Đang tải thông tin tài khoản & danh sách TikTok...")

        uiScope.launch {
            val profileEndpoints = listOf(
                "$API_BASE/user/auth/me",
                "$API_BASE/user/profile",
                "$API_BASE/auth/me"
            )
            for (ep in profileEndpoints) {
                val (code, body) = httpRequest("GET", ep, headers)
                if (code == 200 && body != null) {
                    val dataObj = body.optJSONObject("data") ?: body
                    val uname = dataObj.optString("username").ifBlank {
                        dataObj.optString("email").ifBlank {
                            dataObj.optString("name", "F4F User")
                        }
                    }
                    val coinVal = parseLongCoin(dataObj, listOf("coin", "balance", "xu"))
                    if (coinVal != null) {
                        currentCoin = coinVal
                    }
                    binding.tvProfileInfo.text = "Tài khoản: $uname"
                    refreshCoinHeader()
                    break
                }
            }

            val (accCode, accBody) = httpRequest(
                "GET",
                "$API_BASE/user/account/quick-switch?type=tiktok",
                headers
            )

            tiktokAccounts.clear()
            if (accCode == 200 && accBody != null) {
                val arr = extractAccountsArray(accBody)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val name = obj.optString("name").ifBlank {
                        obj.optString("username").ifBlank { obj.optString("uid") }
                    }
                    val accId = obj.opt("account_id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
                        ?: obj.opt("id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
                        ?: obj.opt("tiktok_id")?.toString().orEmpty()
                    val status = obj.optString("status", "active")
                    if (name.isNotBlank()) {
                        tiktokAccounts.add(TikTokAccountItem(name, accId, status))
                    }
                }
            }

            val adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                tiktokAccounts
            ).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            binding.spinnerAccounts.adapter = adapter
            appendLog("Đã tải ${tiktokAccounts.size} tài khoản TikTok.")
        }
    }

    private fun extractAccountsArray(root: JSONObject): JSONArray {
        val dataAny = root.opt("data")
        if (dataAny is JSONArray) return dataAny
        if (dataAny is JSONObject) {
            for (key in listOf("items", "accounts", "list", "data")) {
                val sub = dataAny.opt(key)
                if (sub is JSONArray) return sub
            }
        }
        return JSONArray()
    }

    private fun parseLongCoin(obj: JSONObject, keys: List<String>): Long? {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val raw = obj.opt(k)
            when (raw) {
                is Number -> return raw.toLong()
                is String -> {
                    val digits = raw.replace(Regex("[^\\d-]"), "")
                    if (digits.isNotEmpty() && digits != "-") {
                        return digits.toLongOrNull()
                    }
                }
            }
        }
        return null
    }

    private fun extractTaskUrlAndJob(body: JSONObject?): Triple<String?, String?, String?> {
        if (body == null) return Triple(null, null, null)
        val dataObj = body.optJSONObject("data")
        val jobsArr = dataObj?.optJSONArray("jobs")

        var jobId: String? = null
        var jobType: String? = null
        var taskUrl: String? = null

        if (jobsArr != null && jobsArr.length() > 0) {
            val firstJob = jobsArr.optJSONObject(0)
            if (firstJob != null) {
                jobId = firstJob.opt("job_id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
                    ?: firstJob.opt("id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }
                jobType = firstJob.optString("type_job").ifBlank { firstJob.optString("type") }

                for (k in listOf("link", "original_link", "url", "target_url", "profile_url", "tiktok_url")) {
                    val candidate = firstJob.optString(k)
                    if (isValidTaskUrl(candidate)) {
                        taskUrl = candidate
                        break
                    }
                }
                if (taskUrl == null) {
                    for (k in listOf("object_id", "username", "unique_id")) {
                        val u = firstJob.optString(k).trim()
                        if (u.isNotEmpty() && !u.all { it.isDigit() } && !u.contains("/")) {
                            taskUrl = if (u.startsWith("@")) "https://www.tiktok.com/$u" else "https://www.tiktok.com/@$u"
                            break
                        }
                    }
                }
            }
        }
        return Triple(taskUrl, jobId, jobType)
    }

    private fun isValidTaskUrl(url: String): Boolean {
        val low = url.trim().lowercase()
        if (!low.startsWith("http://") && !low.startsWith("https://") && !low.startsWith("snssdk")) {
            return false
        }
        if (listOf("tiktokcdn.com", "ibytedtos.com", "muscdn.com").any { low.contains(it) }) {
            return false
        }
        val cleanPath = low.substringBefore("?")
        if (listOf(".webp", ".jpg", ".jpeg", ".png", ".gif").any { cleanPath.endsWith(it) }) {
            return false
        }
        return low.contains("tiktok.com") || low.contains("vm.tiktok.com") || low.contains("snssdk")
    }

    private fun isLimitReached(body: JSONObject?): Boolean {
        val usage = body?.optJSONObject("data")?.optJSONObject("account_daily_usage") ?: return false
        val reached = usage.optBoolean("reached", false)
        val remaining = if (usage.has("remaining") && !usage.isNull("remaining")) usage.optDouble("remaining", 1.0) else 1.0
        return reached || remaining <= 0.0
    }

    private fun startAutomation() {
        val token = binding.etToken.text.toString().trim()
        if (token.isEmpty()) {
            Toast.makeText(this, "Vui lòng nhập Bearer Token", Toast.LENGTH_SHORT).show()
            return
        }

        val selectedSpinner = binding.spinnerAccounts.selectedItem as? TikTokAccountItem
        val accName = selectedSpinner?.name?.ifBlank { null }
            ?: binding.etManualUid.text.toString().trim().ifEmpty { null }
        val accountId = selectedSpinner?.accountId?.ifBlank { null }
            ?: binding.etManualAccountId.text.toString().trim().ifEmpty { null }

        if (accName == null || accountId == null) {
            Toast.makeText(this, "Hãy tải nick TikTok hoặc nhập tên nick & account_id", Toast.LENGTH_SHORT).show()
            return
        }

        val tapX = binding.etTapX.text.toString().toFloatOrNull() ?: 244f
        val tapY = binding.etTapY.text.toString().toFloatOrNull() ?: 720f
        val delaySec = binding.etDelay.text.toString().toFloatOrNull()?.coerceAtLeast(1f) ?: 5f
        val loops = binding.etLoops.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 10
        val modes = selectedTaskModes()
        val xSign = binding.etXSign.text.toString().trim()

        saveSettings()
        runnerJob?.cancel()
        sessionEarned = 0L
        refreshCoinHeader()

        runnerJob = uiScope.launch {
            val headers = buildHeaders(token, xSign)
            appendLog("Bắt đầu chạy $loops lượt cho nick @$accName (ID: $accountId)...")
            var noTaskStreak = 0

            for (step in 1..loops) {
                if (!isActive) break
                val mode = modes[(step - 1) % modes.size]
                val encUid = URLEncoder.encode(accName, "UTF-8")
                val earnUrl = "$API_BASE/user/earn-coin?platform=tiktok&type=$mode&refresh=1&uid=$encUid"

                val (earnCode, earnBody) = httpRequest("GET", earnUrl, headers)
                if (earnCode !in 200..299 || earnBody == null) {
                    val errMsg = earnBody?.optString("message", "Lỗi gọi earn-coin") ?: "Lỗi mạng"
                    appendLog("Lượt $step/$loops [${mode.uppercase()}]: $errMsg")
                    delay((delaySec * 1000L).toLong())
                    continue
                }

                if (isLimitReached(earnBody)) {
                    appendLog("Nick @$accName đã đạt hạn mức ngày -> dừng.")
                    break
                }

                val (taskUrl, jobId, rawJobType) = extractTaskUrlAndJob(earnBody)
                val jobTypeActual = rawJobType?.ifBlank { mode } ?: mode

                if (taskUrl == null || jobId == null) {
                    noTaskStreak += 1
                    val msg = earnBody.optString("message", "Hết nhiệm vụ")
                    appendLog("Lượt $step/$loops [$mode]: $msg ($noTaskStreak/3) -> nghỉ 15s")
                    if (noTaskStreak >= 3) {
                        appendLog("Hết nhiệm vụ sau 3 lần thử -> dừng.")
                        break
                    }
                    delay(15000L)
                    continue
                }

                noTaskStreak = 0
                appendLog("Lượt $step/$loops [${jobTypeActual.uppercase()}] #$jobId -> Mở link")
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(taskUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure {
                    appendLog("Lỗi mở link: ${it.message}")
                }

                delay((delaySec * 1000L).toLong())
                if (!isActive) break

                val service = FollowAccessibilityService.instance
                if (service != null) {
                    val tapResult = suspendCancellableCoroutine<String> { cont ->
                        service.performSmartInteraction(jobTypeActual, taskUrl, tapX, tapY) { result ->
                            if (cont.isActive) cont.resume(result)
                        }
                    }
                    appendLog(tapResult)
                }

                delay(3000L)
                if (!isActive) break

                val completePayload = JSONObject().apply {
                    put("job_id", jobId.toIntOrNull() ?: jobId)
                    put("account_id", accountId.toIntOrNull() ?: accountId)
                    put("type", "tiktok")
                    put("type_job", jobTypeActual)
                }.toString()

                val (compCode, compBody) = httpRequest(
                    "POST",
                    "$API_BASE/user/earn-coin/complete-job",
                    headers,
                    completePayload
                )

                val compMsg = compBody?.optString("message", "Chưa nhận được xu") ?: "Lỗi"
                val dataObj = compBody?.optJSONObject("data")
                val reward = (dataObj?.let { parseLongCoin(it, listOf("coin_received", "coin")) }
                    ?: compBody?.let { parseLongCoin(it, listOf("coin_received", "coin")) })
                    ?: 0L
                val newBalance = dataObj?.let { parseLongCoin(it, listOf("current_balance", "balance", "new_coin", "coin")) }
                    ?: compBody?.let { parseLongCoin(it, listOf("current_balance", "balance", "new_coin", "coin")) }

                val success = compCode in 200..299 &&
                    compBody?.has("errors") != true &&
                    (reward > 0L || compMsg.contains("thành công", true) || compMsg.contains("success", true))

                if (success) {
                    val earnedNow = if (reward > 0L) reward else 0L
                    sessionEarned += earnedNow
                    if (newBalance != null) {
                        currentCoin = newBalance
                    } else if (currentCoin != null) {
                        currentCoin = currentCoin!! + earnedNow
                    }
                    refreshCoinHeader()
                    appendLog("OK #${jobId} [${jobTypeActual.uppercase()}] +$earnedNow xu | Tổng phiên: +$sessionEarned xu")
                } else {
                    appendLog("[-] #$jobId: $compMsg")
                }

                if (isLimitReached(compBody)) {
                    appendLog("Nick @$accName đạt hạn mức ngày -> dừng.")
                    break
                }

                if (step < loops) {
                    delay((delaySec * 1000L).toLong())
                }
            }

            appendLog("Hoàn tất phiên chạy.")
        }
    }

    private fun stopAutomation(reason: String) {
        runnerJob?.cancel()
        runnerJob = null
        appendLog(reason)
    }
}
