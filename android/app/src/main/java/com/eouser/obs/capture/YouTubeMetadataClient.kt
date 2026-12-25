package com.eouser.obs.capture
import com.eouser.obs.BuildConfig
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
object YouTubeMetadataClient {
    private val baseUrl: String get() = BuildConfig.YOUTUBE_BACKEND_URL.trimEnd('/')
    private fun connection(path: String, method: String): HttpURLConnection {
        require(baseUrl.startsWith("https://") && !baseUrl.contains("YOUR-")) { "O backend do YouTube ainda não foi configurado." }
        return (URL("$baseUrl$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15000
            readTimeout = 30000
            doInput = true
        }
    }
    private fun response(connection: HttpURLConnection): JSONObject {
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            val message = runCatching { JSONObject(body).optString("error") }.getOrNull()
            throw IllegalStateException(message?.takeIf { it.isNotBlank() } ?: "Backend respondeu HTTP $code.")
        }
        return JSONObject(body)
    }
    fun exchangeCode(code: String): JSONObject {
        val conn = connection("/oauth/exchange", "POST")
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.outputStream.use { it.write(JSONObject().put("code", code).toString().toByteArray(Charsets.UTF_8)) }
        return try { response(conn) } finally { conn.disconnect() }
    }
    fun updateMetadata(sessionToken: String, title: String, description: String, thumbnail: ByteArray): JSONObject {
        require(thumbnail.isNotEmpty() && thumbnail.size <= 2_000_000) { "A miniatura precisa ter até 2 MB." }
        val boundary = "OBSAndroid-\${System.currentTimeMillis()}"
        val conn = connection("/youtube/metadata", "POST")
        conn.doOutput = true
        conn.setRequestProperty("Authorization", "Bearer $sessionToken")
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        conn.setRequestProperty("Accept", "application/json")
        conn.outputStream.buffered().use { out ->
            fun textPart(name: String, value: String) {
                out.write("--$boundary\\r\\n".toByteArray())
                out.write("Content-Disposition: form-data; name=\\"$name\\"\\r\\n\\r\\n".toByteArray())
                out.write(value.toByteArray(Charsets.UTF_8))
                out.write("\\r\\n".toByteArray())
            }
            textPart("title", title)
            textPart("description", description)
            out.write("--$boundary\\r\\n".toByteArray())
            out.write("Content-Disposition: form-data; name=\\"thumbnail\\"; filename=\\"obs-thumbnail.jpg\\"\\r\\n".toByteArray())
            out.write("Content-Type: image/jpeg\\r\\n\\r\\n".toByteArray())
            out.write(thumbnail)
            out.write("\\r\\n--$boundary--\\r\\n".toByteArray())
        }
        return try { response(conn) } finally { conn.disconnect() }
    }
}
