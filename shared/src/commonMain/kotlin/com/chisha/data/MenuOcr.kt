package com.chisha.data

import com.chisha.core.PlatformStore
import com.chisha.core.chLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** 菜单识别的 key。全空也能用，只是走公共接口，慢一点、准度差一点。 */
@Serializable
data class OcrKeys(
    val tencentId: String = "",
    val tencentSecret: String = "",
    val baiduKey: String = "",
    val baiduSecret: String = "",
    /** 魔搭 ModelScope：OpenAI 兼容接口，走 Qwen 视觉模型直接读图 */
    val msKey: String = "",
) {
    val hasTencent: Boolean get() = tencentId.isNotBlank() && tencentSecret.isNotBlank()
    val hasBaidu: Boolean get() = baiduKey.isNotBlank() && baiduSecret.isNotBlank()
    val hasMs: Boolean get() = msKey.isNotBlank()
}

data class OcrOutcome(
    /** 换行分隔的原始文字，交给 MenuParser 切菜名 */
    val text: String,
    /** 实际干了活的通道，界面上给个交代 */
    val provider: String,
    val ms: Long,
)

/**
 * 云端识菜：腾讯云 → 百度 → 魔搭 Qwen-VL → OCR.space。
 *
 * 国内几家都要 key，填了就优先走，没填就往后落，最后兜到公共接口。
 * 任何一家挂了记 5 分钟冷却，下一次直接跳过，不让一次失败拖住整张菜单。
 */
object MenuOcr {
    private const val KEY = "ocr.json"
    private const val COOLDOWN_MS = 5 * 60 * 1000L

    /** 魔搭：实测 3.8-Flash-Next 约 2 秒读完整页菜单，排队时退到大模型兜一次 */
    private const val MS_URL = "https://api-inference.modelscope.cn/v1/chat/completions"
    private const val MS_MODEL_FAST = "Qwen/Qwen3.8-Flash-Next"
    private const val MS_MODEL_HEAVY = "Qwen/Qwen3.5-122B-A10B"

    private val MS_PROMPT = """
        这是一张餐厅菜单的照片。请把上面的菜品逐道抄下来，一道一行，格式严格为：菜名|价格
        价格只写阿拉伯数字（单位元）；菜单上没标价就只写菜名，不要猜、不要编。
        分类标题、店名、地址、电话、营业时间、说明文字一律不要。
        只输出这些行，不加序号，不加任何解释。
    """.trimIndent()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private var cached: OcrKeys? = null
    private val cooldownUntil = mutableMapOf<String, Long>()
    private var baiduToken: String? = null
    private var baiduTokenAt = 0L

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    fun keys(): OcrKeys {
        cached?.let { return it }
        val loaded = runCatching {
            PlatformStore.read(KEY)?.takeIf { it.isNotBlank() }?.let { json.decodeFromString<OcrKeys>(it) }
        }.getOrNull() ?: OcrKeys()
        cached = loaded
        return loaded
    }

    fun saveKeys(k: OcrKeys) {
        cached = k
        cooldownUntil.clear()
        baiduToken = null
        PlatformStore.write(KEY, json.encodeToString(k))
    }

    /** 界面上显示「这次会用哪个服务」 */
    fun activeLabel(): String {
        val k = keys()
        return when {
            k.hasTencent -> "腾讯云 OCR"
            k.hasBaidu -> "百度 OCR"
            k.hasMs -> "魔搭 Qwen 视觉"
            else -> "公共接口"
        }
    }

    /** 失败一定会抛异常，调用方据此提示「换张图 / 填个 key」 */
    suspend fun recognize(jpeg: ByteArray): OcrOutcome = withContext(Dispatchers.IO) {
        if (jpeg.isEmpty()) throw IOException("图片是空的")
        val k = keys()
        val plan = buildList {
            if (k.hasTencent) add("tencent")
            if (k.hasBaidu) add("baidu")
            if (k.hasMs) add("modelscope")
            add("ocrspace")
        }

        val started = PlatformStore.nowMillis()
        val failures = mutableListOf<String>()

        for (id in plan) {
            val until = cooldownUntil[id] ?: 0L
            if (PlatformStore.nowMillis() < until) {
                failures += "${labelOf(id)} 刚失败过，先跳过"
                continue
            }
            try {
                val text = when (id) {
                    "tencent" -> tencent(jpeg, k)
                    "baidu" -> baidu(jpeg, k)
                    "modelscope" -> modelScope(jpeg, k)
                    else -> ocrSpace(jpeg)
                }
                if (text.isBlank()) throw IOException("没返回文字")
                cooldownUntil.remove(id)
                val ms = PlatformStore.nowMillis() - started
                chLog("OCR $id ok chars=${text.length} cost=${ms}ms")
                return@withContext OcrOutcome(text, labelOf(id), ms)
            } catch (e: Exception) {
                val msg = e.message ?: e::class.simpleName ?: "未知错误"
                chLog("OCR $id fail $msg")
                cooldownUntil[id] = PlatformStore.nowMillis() + COOLDOWN_MS
                failures += "${labelOf(id)}：$msg"
            }
        }
        throw IOException(failures.joinToString("；").ifBlank { "没有可用的识别服务" })
    }

    private fun labelOf(id: String): String = when (id) {
        "tencent" -> "腾讯云"
        "baidu" -> "百度"
        "modelscope" -> "魔搭"
        else -> "公共接口"
    }

    // ---------------- 腾讯云 通用印刷体识别 ----------------

    private fun tencent(jpeg: ByteArray, k: OcrKeys): String {
        val host = "ocr.tencentcloudapi.com"
        val service = "ocr"
        val action = "GeneralBasicOCR"
        val version = "2018-11-19"
        val ts = PlatformStore.nowMillis() / 1000
        val date = utcDate(ts)
        val contentType = "application/json; charset=utf-8"
        val payload = "{\"ImageBase64\":\"${b64(jpeg)}\"}"

        val canonicalHeaders = "content-type:$contentType\nhost:$host\n"
        val signedHeaders = "content-type;host"
        val canonicalRequest = "POST\n/\n\n$canonicalHeaders\n$signedHeaders\n" + sha256Hex(payload)
        val scope = "$date/$service/tc3_request"
        val stringToSign = "TC3-HMAC-SHA256\n$ts\n$scope\n" + sha256Hex(canonicalRequest)

        val kDate = hmacSha256(("TC3" + k.tencentSecret).toByteArray(), date)
        val kService = hmacSha256(kDate, service)
        val kSigning = hmacSha256(kService, "tc3_request")
        val signature = hmacSha256(kSigning, stringToSign).toHex()

        val auth = "TC3-HMAC-SHA256 Credential=${k.tencentId}/$scope, " +
            "SignedHeaders=$signedHeaders, Signature=$signature"

        val req = Request.Builder()
            .url("https://$host/")
            .header("Authorization", auth)
            .header("Content-Type", contentType)
            .header("X-TC-Action", action)
            .header("X-TC-Version", version)
            .header("X-TC-Timestamp", ts.toString())
            .header("X-TC-Region", "ap-guangzhou")
            .post(payload.toRequestBody(contentType.toMediaType()))
            .build()

        val body = exec(req)
        val root = json.parseToJsonElement(body).jsonObject
        val resp = root["Response"]?.jsonObject ?: throw IOException("返回格式不对")
        resp["Error"]?.jsonObject?.let { err ->
            val m = err["Message"]?.jsonPrimitive?.contentOrNull ?: "调用失败"
            throw IOException(m)
        }
        val arr = resp["TextDetections"]?.jsonArray ?: throw IOException("没返回文字")
        return arr.mapNotNull { it.jsonObject["DetectedText"]?.jsonPrimitive?.contentOrNull }
            .joinToString("\n")
    }

    // ---------------- 百度 通用文字识别（不需要签名） ----------------

    private fun baidu(jpeg: ByteArray, k: OcrKeys): String {
        val token = baiduAccessToken(k)
        val form = "image=" + URLEncoder.encode(b64(jpeg), "UTF-8")
        val req = Request.Builder()
            .url("https://aip.baidubce.com/rest/2.0/ocr/v1/general_basic?access_token=$token")
            .header("Content-Type", "application/x-www-form-urlencoded")
            .post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .build()

        val body = exec(req)
        val root = json.parseToJsonElement(body).jsonObject
        root["error_msg"]?.jsonPrimitive?.contentOrNull?.let { msg ->
            // token 过期时百度会回 error_code，清掉缓存下次重新取
            if (root["error_code"] != null) {
                baiduToken = null
                throw IOException(msg)
            }
        }
        val arr = root["words_result"]?.jsonArray ?: throw IOException("没返回文字")
        return arr.mapNotNull { it.jsonObject["words"]?.jsonPrimitive?.contentOrNull }
            .joinToString("\n")
    }

    private fun baiduAccessToken(k: OcrKeys): String {
        val cachedToken = baiduToken
        if (cachedToken != null && PlatformStore.nowMillis() - baiduTokenAt < 25L * 24 * 3600 * 1000) return cachedToken

        val url = "https://aip.baidubce.com/oauth/2.0/token" +
            "?grant_type=client_credentials" +
            "&client_id=" + URLEncoder.encode(k.baiduKey, "UTF-8") +
            "&client_secret=" + URLEncoder.encode(k.baiduSecret, "UTF-8")
        val req = Request.Builder().url(url).post(ByteArray(0).toRequestBody(null)).build()
        val body = exec(req)
        val root = json.parseToJsonElement(body).jsonObject
        val token = root["access_token"]?.jsonPrimitive?.contentOrNull
            ?: throw IOException(root["error_description"]?.jsonPrimitive?.contentOrNull ?: "取 token 失败")
        baiduToken = token
        baiduTokenAt = PlatformStore.nowMillis()
        return token
    }

    // ---------------- 魔搭 ModelScope：Qwen 视觉直接读图 ----------------

    private fun modelScope(jpeg: ByteArray, k: OcrKeys): String {
        var last: Exception? = null
        // 快档排队或抽风时退到更轻的那档，宁可粗一点也不让用户干等
        for (model in listOf(MS_MODEL_FAST, MS_MODEL_HEAVY)) {
            try {
                return modelScopeOnce(jpeg, k, model)
            } catch (e: Exception) {
                last = e
                chLog("OCR modelscope $model fail ${e.message}")
            }
        }
        throw last ?: IOException("魔搭调用失败")
    }

    private fun modelScopeOnce(jpeg: ByteArray, k: OcrKeys, model: String): String {
        val payload = buildJsonObject {
            put("model", model)
            put("temperature", 0.05)
            put("max_tokens", 1600)
            // 魔搭 Qwen 必须显式关思考，否则草稿吃掉大半预算，还平白慢十几秒
            put("enable_thinking", false)
            if (model.contains("122B")) {
                // 这类大模型不认 enable_thinking，只认 chat_template_kwargs，还得再补一个 thinking
                putJsonObject("chat_template_kwargs") { put("enable_thinking", false) }
                putJsonObject("thinking") { put("type", "disabled") }
            }
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "system")
                    put("content", "你是菜单文字转录器。只输出用户要求的文本行，不解释、不寒暄。")
                }
                addJsonObject {
                    put("role", "user")
                    putJsonArray("content") {
                        addJsonObject {
                            put("type", "image_url")
                            putJsonObject("image_url") {
                                put("url", "data:image/jpeg;base64,${b64(jpeg)}")
                            }
                        }
                        addJsonObject {
                            put("type", "text")
                            put("text", MS_PROMPT)
                        }
                    }
                }
            }
        }

        val req = Request.Builder()
            .url(MS_URL)
            .header("Authorization", "Bearer ${k.msKey}")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        val body = exec(req)
        val root = json.parseToJsonElement(body).jsonObject
        root["error"]?.let { err ->
            val msg = runCatching { err.jsonObject["message"]?.jsonPrimitive?.contentOrNull }.getOrNull()
            throw IOException(msg ?: "魔搭返回错误")
        }
        val content = root["choices"]?.jsonArray?.firstOrNull()
            ?.jsonObject?.get("message")?.jsonObject?.get("content")
            ?: throw IOException("魔搭没返回内容")
        val text = (content as? JsonPrimitive)?.contentOrNull
            ?: (content as? JsonArray)?.joinToString("") {
                it.jsonObject["text"]?.jsonPrimitive?.contentOrNull ?: ""
            }
            ?: throw IOException("魔搭没返回内容")
        return text.trim().removePrefix("```").removeSuffix("```").trim()
    }

    // ---------------- OCR.space（海外兜底，免配置） ----------------

    private fun ocrSpace(jpeg: ByteArray): String {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("apikey", OCR_SPACE_DEMO_KEY)
            .addFormDataPart("language", "chs")
            .addFormDataPart("scale", "true")
            .addFormDataPart("isOverlayRequired", "false")
            .addFormDataPart("OCREngine", "2")
            .addFormDataPart("file", "menu.jpg", jpeg.toRequestBody("image/jpeg".toMediaType()))
            .build()

        val req = Request.Builder()
            .url("https://api.ocr.space/parse/image")
            .post(body)
            .build()

        val raw = exec(req)
        val root = json.parseToJsonElement(raw).jsonObject
        val exit = root["OCRExitCode"]?.jsonPrimitive?.contentOrNull
        val errored = root["IsErroredOnProcessing"]?.jsonPrimitive?.contentOrNull == "true"
        if (errored) {
            val msg = root["ErrorMessage"]?.let { el ->
                runCatching { el.jsonArray.joinToString(" ") { it.jsonPrimitive.contentOrNull ?: "" } }.getOrNull()
                    ?: el.jsonPrimitive.contentOrNull
            }
            throw IOException(msg ?: "识别失败($exit)")
        }
        val arr = root["ParsedResults"]?.jsonArray ?: throw IOException("没返回文字")
        return arr.mapNotNull { it.jsonObject["ParsedText"]?.jsonPrimitive?.contentOrNull }
            .joinToString("\n")
    }

    // ---------------- 底层 ----------------

    private fun exec(req: Request): String {
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code} ${text.take(80)}")
            }
            if (text.isBlank()) throw IOException("返回空内容")
            return text
        }
    }

    private const val OCR_SPACE_DEMO_KEY = "helloworld"

    private fun utcDate(epochSecond: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(epochSecond * 1000))

    private fun sha256Hex(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).toHex()

    private fun hmacSha256(key: ByteArray, msg: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(msg.toByteArray())
    }

    private fun ByteArray.toHex(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    private const val HEX = "0123456789abcdef"

    /**
     * 自己写 base64：android.util.Base64 只在安卓有，java.util.Base64 又要 API 26，
     * 这里两边共用一个实现最省事。
     */
    private fun b64(data: ByteArray): String {
        val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val sb = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else 0
            sb.append(table[b0 ushr 2])
            sb.append(table[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            sb.append(if (i + 1 < data.size) table[((b1 and 0x0F) shl 2) or (b2 ushr 6)] else '=')
            sb.append(if (i + 2 < data.size) table[b2 and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }
}
