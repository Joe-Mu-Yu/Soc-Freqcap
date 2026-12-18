// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/** Private installation ID, guest quota and guest suggestions only. No sign-in flow. */
internal object SocCloud {
    private const val BASE = BuildConfig.SOC_API_BASE
    private const val JSON = "application/json; charset=utf-8"
    private const val RESPONSE_LIMIT = 16384
    private val errorPattern = Regex("[A-Z_]{1,64}")
    private val dates = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    private val tuning = mapOf("FSM_ALPHA" to 0..1000, "FSM_TICK_S" to 1..10, "FSM_LEARN_RATE" to 10..500)
    private val smartTuning = mapOf("FSM_BATTERY_BIAS" to 0..1000, "FSM_LEARN_PROGRESS" to -1..1000,
        "FSM_LEARN_RATE" to 0..1000)
    private val fixedTuning = mapOf("CPU_PCT_BIG" to 35..100, "CPU_PCT_MID2" to 35..100,
        "CPU_PCT_MID" to 35..100, "CPU_PCT_LITTLE" to 35..100, "GPU_PCT" to 30..100)
    private val appTuning = mapOf("APP_CPU_BIG_PCT" to 35..100, "APP_CPU_OTHER_PCT" to 35..100, "APP_GPU_PCT" to 30..100)
    private val packagePattern = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")
    private val work = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(4)) { r ->
        Thread(r, "sf-cloud").apply { isDaemon = true }
    }

    fun submit(context: Context, op: GuestOp, raw: String, done: (JSONObject) -> Unit) {
        if (raw.length > 4096 || (op == GuestOp.QUOTA && raw != "{}")) { done(failure("BAD_REQUEST")); return }
        if (BASE.isEmpty()) { done(failure("BACKEND_NOT_CONFIGURED")); return }
        val app = context.applicationContext
        try {
            work.execute {
                val result = try { operate(app, op, raw) }
                catch (_: IOException) { failure("NETWORK_ERROR") }
                catch (_: Exception) { failure("BAD_RESPONSE") }
                done(result)
            }
        } catch (_: RejectedExecutionException) { done(failure("CLIENT_BUSY")) }
    }

    private fun failure(code: String, quota: JSONObject? = null) = JSONObject()
        .put("ok", false).put("error", code).apply { if (quota != null) put("quota", quota) }

    private fun readBounded(stream: java.io.InputStream?): JSONObject {
        if (stream == null) throw IllegalArgumentException()
        return stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(2048)
            while (true) {
                val len = input.read(buf)
                if (len < 0) break
                if (out.size() + len > RESPONSE_LIMIT) throw IllegalArgumentException()
                out.write(buf, 0, len)
            }
            JSONObject(out.toString("UTF-8"))
        }
    }

    private fun integer(obj: JSONObject, field: String, range: IntRange): Int {
        val value = obj.get(field)
        require(value is Int && value in range)
        return value
    }

    private fun quota(data: JSONObject): JSONObject {
        val limit = integer(data, "limit", 3..3)
        val used = integer(data, "used", 0..limit)
        val remaining = integer(data, "remaining", 0..limit)
        val day = data.getString("day")
        require(used + remaining == limit && dates.matches(day))
        return JSONObject().put("limit", limit).put("used", used).put("remaining", remaining).put("day", day)
    }

    private fun suggestion(data: JSONObject, input: JSONObject): JSONObject {
        val result = data.getJSONObject("recommendation")
        if (input.has("strategy")) {
            val request = input.getJSONObject("strategy")
            require(request.get("version") == KinApi.VERSION && !input.has("answers"))
            val axes = request.getJSONObject("current").keys().asSequence().toSet()
            val valid = kinAdvice(data, axes)
            return JSONObject().put("summary",valid.summary).put("steps",JSONObject(valid.steps))
        }
        val text = result.getString("summary")
        require(text.isNotBlank() && text.length <= 640)
        val changeSet = result.getJSONObject("changes")
        val clean = JSONObject().put("summary", text)
        val counters = JSONObject()
        val context = input.optJSONObject("context")
        val keys = if (context == null) {
            require(!result.has("scope") && !result.has("strategy") && !result.has("target"))
            tuning
        } else {
            val strategy = context.getJSONObject("config").getString("strategy")
            require(strategy in setOf("smart", "cap") && result.getString("strategy") == strategy)
            clean.put("strategy", strategy)
            val target = context.optJSONObject("app")?.getString("package")
            if (target != null) {
                require(target.length <= 160 && packagePattern.matches(target))
                require(result.getString("scope") == "app" && result.getString("target") == target)
                clean.put("scope", "app").put("target", target)
                appTuning
            } else {
                require(result.getString("scope") == "device" && !result.has("target"))
                clean.put("scope", "device")
                if (strategy != "smart") fixedTuning else smartTuning
                    .also {
                        val current = input.getJSONObject("telemetry").getJSONObject("current")
                        for ((key, range) in smartTuning) {
                            val old = integer(current, key, range)
                            if (!changeSet.has(key)) continue
                            val next = integer(changeSet, key, range)
                            require(next != old && (key != "FSM_BATTERY_BIAS" || kotlin.math.abs(next - old) <= 500))
                        }
                    }
            }
        }
        require(changeSet.length() in 1..minOf(keys.size, 3))
        changeSet.keys().forEach { key -> counters.put(key, integer(changeSet, key, keys[key] ?: error("key"))) }
        return clean.put("changes", counters)
    }

    // 沿用安装随机标识和原存储键。升级不创建第二份额度，不读取硬件标识。
    private fun guestBody(context: Context, raw: String): String {
        val prefs = context.getSharedPreferences("soc_ai_guest", Context.MODE_PRIVATE)
        val id = prefs.getString("installation", null) ?: java.util.UUID.randomUUID().toString().replace("-", "").also {
            check(prefs.edit().putString("installation", it).commit())
        }
        val obj=JSONObject(raw)
        require(!obj.has("installation") && !obj.has("installationId"))
        val kin=obj.has("strategy")
        if(kin)require(!obj.has("answers") && !obj.has("context") && obj.getJSONObject("telemetry").has("current"))
        return obj.put(if(kin) "installationId" else "installation",id).toString()
    }

    private fun operate(context:Context, op:GuestOp, raw:String):JSONObject {
        val body = guestBody(context,raw).toByteArray(Charsets.UTF_8)
        if(body.size !in 2..4096)return failure("BAD_REQUEST")
        val connection = URL(BASE + op.path).openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 7000
            connection.readTimeout = if(op==GuestOp.TUNE || op==GuestOp.KIN)42000 else 10000
            connection.requestMethod = "POST"
            connection.setRequestProperty("Accept", "application/json")
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", JSON)
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            if (status == 404) return failure("GUEST_UNAVAILABLE")
            if (status == 401) return failure("UNAUTHORIZED")
            if (status in 300..399 || status == 404 || status == 502 || status == 504) {
                // A provider can legitimately return 502 with an API error code; distinguish it from nginx.
                if (status != 502 || connection.contentType?.startsWith("application/json", true) != true) {
                    return failure("SERVICE_UNAVAILABLE")
                }
            }
            if (connection.contentType?.substringBefore(';')?.trim()?.equals("application/json", true) != true) {
                return failure("SERVICE_UNAVAILABLE")
            }
            val data = readBounded(if (status in 200..299) connection.inputStream else connection.errorStream)
            if (status !in 200..299) {
                val code = data.optJSONObject("error")?.optString("code").orEmpty()
                val left = data.optJSONObject("quota")?.let(::quota)
                if (code == "INVALID_TUNE_REQUEST" && JSONObject(raw).has("strategy")) return failure("STRATEGY_UNAVAILABLE",left)
                return failure(if (errorPattern.matches(code)) code else "SERVICE_UNAVAILABLE", left)
            }
            val response=JSONObject().put("ok", true).put("quota",quota(data.getJSONObject("quota")))
            if(op==GuestOp.TUNE || op==GuestOp.KIN)response.put("recommendation", suggestion(data,JSONObject(raw)))
            return response
        } finally { connection.disconnect() }
    }
}
