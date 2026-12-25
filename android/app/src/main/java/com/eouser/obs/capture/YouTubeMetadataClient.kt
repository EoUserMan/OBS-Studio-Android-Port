package com.eouser.obs.capture

import android.content.Context
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.signin.GoogleSignIn
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object YouTubeMetadataClient {
    private const val YOUTUBE_SCOPE = "oauth2:https://www.googleapis.com/auth/youtube"

    fun updateMetadata(
        context: Context,
        title: String,
        description: String,
        thumbnail: ByteArray,
        streamKey: String
    ): JSONObject {
        require(title.isNotBlank() && title.length <= 100) { "O título deve ter no máximo 100 caracteres." }
        require(description.length <= 5000) { "A descrição deve ter no máximo 5.000 caracteres." }
        require(streamKey.isNotBlank()) { "Informe a chave RTMP do canal." }
        require(thumbnail.isNotEmpty() && thumbnail.size <= 2_000_000) {
            "A miniatura precisa ter até 2 MB."
        }
        val account = GoogleSignIn.getLastSignedInAccount(context)?.account
            ?: throw IllegalStateException("Conecte a conta do YouTube novamente em CONTAS.")
        val accessToken = GoogleAuthUtil.getToken(context, account, YOUTUBE_SCOPE)
        val streamId = findStreamId(accessToken, streamKey)
        val broadcast = findBroadcast(accessToken, streamId)
        val broadcastId = broadcast.optString("id")
        if (broadcastId.isBlank()) throw IllegalStateException("O YouTube não retornou o ID da transmissão.")

        val snippet = broadcast.optJSONObject("snippet")
            ?: throw IllegalStateException("A transmissão não possui dados editáveis.")
        snippet.put("title", title)
        snippet.put("description", description)
        val update = JSONObject().put("id", broadcastId).put("snippet", snippet)
        requestJson(
            "https://www.googleapis.com/youtube/v3/liveBroadcasts?part=snippet",
            "PUT", accessToken, update.toString()
        )

        val uploadUrl = "https://www.googleapis.com/upload/youtube/v3/thumbnails/set" +
            "?videoId=" + URLEncoder.encode(broadcastId, "UTF-8") + "&uploadType=media"
        requestBytes(uploadUrl, accessToken, thumbnail)
        return JSONObject()
            .put("ok", true)
            .put("broadcast_id", broadcastId)
            .put("title", title)
            .put("thumbnail_uploaded", true)
    }

    private fun findStreamId(accessToken: String, streamKey: String): String {
        val url = "https://www.googleapis.com/youtube/v3/liveStreams?part=id,cdn,snippet,status&mine=true&maxResults=50"
        val items = requestJson(url, "GET", accessToken).optJSONArray("items")
        if (items != null) {
            for (index in 0 until items.length()) {
                val stream = items.getJSONObject(index)
                if (stream.optJSONObject("cdn")?.optJSONObject("ingestionInfo")
                        ?.optString("streamName") == streamKey) {
                    return stream.optString("id").takeIf { it.isNotBlank() }
                        ?: throw IllegalStateException("O YouTube não retornou o ID do fluxo.")
                }
            }
        }
        throw IllegalStateException("A chave RTMP informada não foi encontrada entre os fluxos do seu canal. Confira se ela pertence à conta YouTube conectada.")
    }

    private fun findBroadcast(accessToken: String, streamId: String): JSONObject {
        for (status in listOf("upcoming", "active")) {
            val url = "https://www.googleapis.com/youtube/v3/liveBroadcasts" +
                "?part=id,snippet,contentDetails,status&mine=true&broadcastStatus=$status&maxResults=50"
            val items = requestJson(url, "GET", accessToken).optJSONArray("items") ?: continue
            for (index in 0 until items.length()) {
                val broadcast = items.getJSONObject(index)
                val boundStreamId = broadcast.optJSONObject("contentDetails")?.optString("boundStreamId")
                if (boundStreamId == streamId) return broadcast
            }
        }
        throw IllegalStateException(
            "Não encontrei uma transmissão futura ou ativa vinculada a essa chave. Crie/vincule o evento no YouTube Studio antes de iniciar pelo OBS Android."
        )
    }

    private fun requestJson(
        address: String,
        method: String,
        accessToken: String,
        body: String? = null
    ): JSONObject {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15000
            readTimeout = 30000
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        return try {
            if (body != null) connection.outputStream.use {
                it.write(body.toByteArray(Charsets.UTF_8))
            }
            readResponse(connection)
        } finally {
            connection.disconnect()
        }
    }

    private fun requestBytes(address: String, accessToken: String, bytes: ByteArray): JSONObject {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 45000
            doOutput = true
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", "image/jpeg")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            connection.outputStream.use { it.write(bytes) }
            readResponse(connection)
        } finally {
            connection.disconnect()
        }
    }

    private fun readResponse(connection: HttpURLConnection): JSONObject {
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            val message = runCatching {
                JSONObject(body).optJSONObject("error")?.optString("message")
                    ?: JSONObject(body).optString("error")
            }.getOrNull()
            throw IllegalStateException(
                message?.takeIf { it.isNotBlank() } ?: "YouTube respondeu HTTP $code."
            )
        }
        return if (body.isBlank()) JSONObject().put("ok", true) else JSONObject(body)
    }
}
