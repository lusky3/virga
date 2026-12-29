package app.lusk.virga.core.rclone.api

import app.lusk.virga.core.common.error.VirgaError
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Thin client for the rclone remote-control HTTP+JSON API. Every endpoint is a
 * POST to `/<command>` with a JSON body; auth is HTTP Basic with the per-session
 * credentials the daemon was started with.
 *
 * See https://rclone.org/rc/ for the command catalogue.
 */
class RcApiClient(
    private val httpClient: OkHttpClient,
    private val json: Json = DefaultJson,
) {
    /**
     * Calls [command] (e.g. "config/listremotes") with [params] and returns the
     * parsed JSON object response. Throws [VirgaError] on transport/HTTP errors.
     */
    suspend fun call(
        baseUrl: String,
        user: String,
        pass: String,
        command: String,
        params: JsonObject = JsonObject(emptyMap()),
    ): JsonObject = execute(baseUrl, user, pass, command, params, httpClient)

    /**
     * Like [call] for a command that sends nothing until it has finished (listing a
     * huge folder): waits up to [readTimeoutMs] for the answer instead of the client's
     * default. Cancelling the calling coroutine aborts the HTTP call right away.
     */
    suspend fun callLongRunning(
        baseUrl: String,
        user: String,
        pass: String,
        command: String,
        params: JsonObject,
        readTimeoutMs: Long,
    ): JsonObject = execute(
        baseUrl, user, pass, command, params,
        httpClient.newBuilder().readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS).build(),
    )

    private suspend fun execute(
        baseUrl: String,
        user: String,
        pass: String,
        command: String,
        params: JsonObject,
        client: OkHttpClient,
    ): JsonObject = withContext(Dispatchers.IO) {
        val body = json.encodeToString(JsonObject.serializer(), params)
            .toRequestBody(null)
        val request = Request.Builder()
            .url("$baseUrl/$command")
            .header("Authorization", Credentials.basic(user, pass))
            // rclone's rcserver does an exact string compare against
            // "application/json" — adding a charset suffix makes it skip
            // body parsing and treat every input parameter as missing. We
            // attach the header explicitly so OkHttp can't append the
            // charset for us.
            .header("Content-Type", "application/json")
            .post(body)
            .build()

        val httpCall = client.newCall(request)
        coroutineScope {
            // execute() blocks and ignores coroutine cancellation: this watcher aborts the
            // HTTP call the moment the caller is cancelled.
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    httpCall.cancel()
                }
            }
            try {
                httpCall.execute().use { response -> parseResponse(response) }
            } catch (e: IOException) {
                // A call aborted by the watcher is a cancellation, not a network failure.
                ensureActive()
                throw VirgaError.Network("Could not reach rclone daemon: ${e.message}", e)
            } finally {
                watcher.cancel()
            }
        }
    }

    private fun parseResponse(response: Response): JsonObject {
        val text = response.body?.string().orEmpty()
        if (!response.isSuccessful) {
            throw VirgaError.Rclone(
                exitCode = response.code,
                message = rcErrorMessage(text, response.code),
            )
        }
        if (text.isBlank()) return JsonObject(emptyMap())
        // A 2xx with a malformed body would otherwise throw a raw
        // SerializationException, breaking the "throws only VirgaError"
        // contract every caller relies on.
        return runCatching { json.parseToJsonElement(text).asObjectOrEmpty() }
            .getOrElse { e ->
                throw VirgaError.Rclone(
                    exitCode = response.code,
                    message = "rclone returned malformed JSON",
                    cause = e,
                )
            }
    }

    private fun rcErrorMessage(body: String, code: Int): String =
        runCatching {
            (json.parseToJsonElement(body) as? JsonObject)
                ?.get("error")?.toString()?.trim('"')
        }.getOrNull() ?: "rclone RC error (HTTP $code)"

    private fun JsonElement.asObjectOrEmpty(): JsonObject =
        this as? JsonObject ?: JsonObject(emptyMap())

    companion object {
        val DefaultJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
        }
    }
}
