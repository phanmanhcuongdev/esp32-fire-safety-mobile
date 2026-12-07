package vn.cuongdso.pccc.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.QueryMap
import retrofit2.http.Url
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val BASE = "https://iot.cuongdso.id.vn/"
private val jsonType = "application/json".toMediaType()

internal interface BoardApi {
    @GET
    suspend fun get(
        @Url path: String, @Header("X-Authorization") authorization: String,
        @QueryMap query: Map<String, String>
    ): Response<ResponseBody>

    @POST
    suspend fun post(
        @Url path: String, @Header("X-Authorization") authorization: String?, @Body body: RequestBody
    ): Response<ResponseBody>
}

internal class BoardError(val status: Int) : IOException()

internal class ThingsBoard(context: Context) {
    private val storage = SessionStore(context)
    private val lock = Mutex()
    private val tokens = MutableStateFlow<Tokens?>(null)
    @Volatile private var sessionGeneration = 0L
    private val mutableUser = MutableStateFlow<String?>(null)
    val user = mutableUser.asStateFlow()
    private val client = OkHttpClient.Builder()
        .callTimeout(15, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .build()
    private val api = Retrofit.Builder().baseUrl(BASE).client(client).build().create(BoardApi::class.java)

    suspend fun restore() {
        lock.withLock { tokens.value = storage.load() }
        if (tokens.value == null) return
        mutableUser.value = requireTenant(get("api/auth/user") as JSONObject)
    }

    suspend fun login(email: String, password: String) = lock.withLock {
        val candidate = Tokens.from(
            read(api.post("api/auth/login", null, JSONObject()
                .put("username", email).put("password", password).body())) as JSONObject
        )
        val account = requireTenant(
            read(api.get("api/auth/user", bearer(candidate), emptyMap())) as JSONObject
        )
        storage.save(candidate)
        sessionGeneration++
        tokens.value = candidate
        mutableUser.value = account
    }

    suspend fun logout() = lock.withLock {
        storage.clear()
        sessionGeneration++
        tokens.value = null
        mutableUser.value = null
    }

    private fun requireTenant(account: JSONObject): String {
        if (account.optString("authority") != "TENANT_ADMIN") throw BoardError(403)
        return account.getString("email")
    }

    suspend fun get(path: String, query: Map<String, String> = emptyMap()): Any =
        authorized { api.get(path, it, query) }

    suspend fun post(path: String, json: JSONObject? = null, replayAfter401: Boolean = false): Any =
        authorized(replayAfter401) {
            api.post(path, it, json?.body() ?: "".toRequestBody(null))
        }

    private suspend fun authorized(replay: Boolean = true, request: suspend (String) -> Response<ResponseBody>): Any {
        val generation = sessionGeneration
        val original = tokens.value ?: throw BoardError(401)
        val response = request(bearer(original))
        if (response.code() != 401 || !replay) return read(response)
        response.errorBody()?.close()
        val current = lock.withLock {
            if (generation != sessionGeneration) throw BoardError(401)
            val latest = tokens.value ?: throw BoardError(401)
            if (latest !== original) latest else refresh(latest)
        }
        return read(request(bearer(current)))
    }

    private suspend fun refresh(previous: Tokens): Tokens {
        val response = api.post("api/auth/token", null, JSONObject().put("refreshToken", previous.refresh).body())
        if (response.code() == 401) {
            sessionGeneration++
            tokens.value = null
            mutableUser.value = null
            storage.clear()
        }
        return Tokens.from(read(response) as JSONObject).also { next ->
            storage.save(next)
            tokens.value = next
        }
    }

    private suspend fun read(response: Response<ResponseBody>): Any = withContext(Dispatchers.IO) {
        if (!response.isSuccessful) {
            response.errorBody()?.close()
            throw BoardError(response.code())
        }
        val raw = response.body()?.use { it.string() }.orEmpty()
        if (raw.isBlank()) JSONObject() else JSONTokener(raw).nextValue()
    }

    suspend fun pages(path: String, extra: Map<String, String> = emptyMap()): List<JSONObject> {
        val items = mutableListOf<JSONObject>()
        var page = 0
        do {
            val response = get(path, extra + mapOf("pageSize" to "50", "page" to page.toString())) as JSONObject
            items += response.getJSONArray("data").objects()
            page++
        } while (response.optBoolean("hasNext"))
        return items
    }

    fun socket(listener: WebSocketListener): okhttp3.WebSocket {
        val current = tokens.value ?: throw BoardError(401)
        val url = (BASE + "api/ws/plugins/telemetry").toHttpUrl().newBuilder()
            .addQueryParameter("token", current.access).build()
        return client.newWebSocket(Request.Builder().url(url).build(), listener)
    }

    private fun bearer(tokens: Tokens) = "Bearer " + tokens.access
    private fun JSONObject.body() = toString().toRequestBody(jsonType)
}

internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).map(::getJSONObject)

internal fun JSONObject.stringOrNull(name: String): String? =
    opt(name)?.takeUnless { it == JSONObject.NULL }?.toString()?.takeIf { it.isNotBlank() }
