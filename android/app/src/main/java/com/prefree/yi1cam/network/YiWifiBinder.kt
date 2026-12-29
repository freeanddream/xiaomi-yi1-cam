package com.prefree.yi1cam.network

import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Environment
import android.os.PatternMatcher
import android.provider.MediaStore
import com.prefree.yi1cam.protocol.MediaType
import com.prefree.yi1cam.protocol.YiMediaFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Android 10+ 환경에서 인터넷이 없는 카메라 Wi-Fi(YDXJ_*)로 프로세스 소켓을 바인딩하고,
 * HTTP 다운로드 및 MediaStore 저장을 처리한다.
 */
class YiWifiBinder(private val context: Context) {

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    @Volatile
    private var boundNetwork: Network? = null

    @Volatile
    private var activeCallback: ConnectivityManager.NetworkCallback? = null

    fun currentSocketFactory(): SocketFactory =
        boundNetwork?.socketFactory ?: SocketFactory.getDefault()

    fun createHttpClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
        boundNetwork?.let { net ->
            builder.socketFactory(net.socketFactory)
        }
        return builder.build()
    }

    /**
     * 이미 연결된 Wi-Fi 네트워크(예: 사용자가 시스템 설정에서 YDXJ_*에 연결한 경우)를 찾아 바인딩한다.
     */
    fun bindExistingWifiIfPresent(): Boolean {
        val networks = connectivityManager.allNetworks
        for (net in networks) {
            val caps = connectivityManager.getNetworkCapabilities(net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                boundNetwork = net
                connectivityManager.bindProcessToNetwork(net)
                return true
            }
        }
        return false
    }

    /**
     * Android 10+(API 29+) 시스템 Wi-Fi 선택 시트를 띄워 YDXJ_* 카메라 Wi-Fi에 직접 연결하고 바인딩한다.
     */
    suspend fun requestYiWifiNetwork(password: String = "1234567890"): Network =
        suspendCancellableCoroutine { cont ->
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                cont.resumeWithException(
                    UnsupportedOperationException("Android 10 이상에서만 자동 Wi-Fi 연결을 지원합니다. 기기 Wi-Fi 설정에서 YDXJ_ 네트워크에 직접 연결해 주세요.")
                )
                return@suspendCancellableCoroutine
            }

            releaseNetworkRequest()

            val specifier = WifiNetworkSpecifier.Builder()
                .setSsidPattern(PatternMatcher("YDXJ_", PatternMatcher.PATTERN_PREFIX))
                .setWpa2Passphrase(password)
                .build()

            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier)
                .build()

            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    boundNetwork = network
                    connectivityManager.bindProcessToNetwork(network)
                    if (cont.isActive) {
                        cont.resume(network)
                    }
                }

                override fun onUnavailable() {
                    if (cont.isActive) {
                        cont.resumeWithException(
                            IOException("YDXJ_ 카메라 Wi-Fi를 찾지 못했거나 연결이 취소되었습니다.")
                        )
                    }
                }

                override fun onLost(network: Network) {
                    if (boundNetwork == network) {
                        boundNetwork = null
                        connectivityManager.bindProcessToNetwork(null)
                    }
                }
            }

            activeCallback = callback
            connectivityManager.requestNetwork(request, callback)

            cont.invokeOnCancellation {
                releaseNetworkRequest()
            }
        }

    fun releaseNetworkRequest() {
        activeCallback?.let { cb ->
            runCatching { connectivityManager.unregisterNetworkCallback(cb) }
        }
        activeCallback = null
        boundNetwork = null
        connectivityManager.bindProcessToNetwork(null)
    }

    /**
     * HTTP 디렉터리 리스팅 폴백 (일부 펌웨어에서 TCP 1282 목록이 비어 있을 때 사용).
     */
    suspend fun listMediaFilesViaHttp(host: String): List<YiMediaFile> = withContext(Dispatchers.IO) {
        val client = createHttpClient()
        val hrefRegex = Regex("""href="([^"]+)"""", RegexOption.IGNORE_CASE)

        fun fetchHtml(url: String): String {
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                return resp.body?.string().orEmpty()
            }
        }

        val rootHtml = fetchHtml("http://$host/DCIM/")
        val folders = hrefRegex.findAll(rootHtml)
            .map { it.groupValues[1].trimEnd('/') }
            .filter { it.endsWith("MEDIA", ignoreCase = true) }
            .distinct()
            .sortedDescending()
            .toList()

        val files = mutableListOf<YiMediaFile>()
        for (folder in folders) {
            val folderHtml = fetchHtml("http://$host/DCIM/$folder/")
            val names = hrefRegex.findAll(folderHtml)
                .map { it.groupValues[1].substringAfterLast('/') }
                .distinct()
                .toList()
            val nameSet = names.toSet()

            for (name in names) {
                val lower = name.lowercase()
                if (lower.endsWith(".thm") || lower.endsWith("_thm.mp4") || lower.endsWith(".sec")) continue
                val type = when {
                    lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> MediaType.PHOTO
                    lower.endsWith(".mp4") || lower.endsWith(".mov") -> MediaType.VIDEO
                    else -> continue
                }
                val stem = name.substringBeforeLast('.')
                val thumbName = when (type) {
                    MediaType.PHOTO -> name
                    MediaType.VIDEO -> listOf("$stem.THM", "$stem.thm").firstOrNull { it in nameSet }
                }
                files.add(
                    YiMediaFile(
                        folder = folder,
                        name = name,
                        remotePath = "/tmp/fuse_d/DCIM/$folder/$name",
                        httpUrl = "http://$host/DCIM/$folder/$name",
                        thumbnailUrl = thumbName?.let { "http://$host/DCIM/$folder/$it" },
                        sizeBytes = 0L,
                        dateTime = "",
                        type = type
                    )
                )
            }
        }
        files.sortedByDescending { it.name }
    }

    /**
     * 카메라의 사진/동영상을 유형별·날짜별 폴더(DCIM/YiCam/<유형>/<YYYY-MM-DD>/)로 저장한다.
     */
    suspend fun downloadToGallery(
        media: YiMediaFile,
        onProgress: (Float) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val client = createHttpClient()
        val req = Request.Builder().url(media.httpUrl).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("다운로드 실패 (HTTP ${resp.code})")
            }
            val body = resp.body ?: throw IOException("빈 응답입니다.")
            val total = body.contentLength().takeIf { it > 0L } ?: media.sizeBytes
            val mimeType = if (media.type == MediaType.PHOTO) "image/jpeg" else "video/mp4"

            val typeFolder = media.category.folderName
            val dateFolder = YiMediaFile.extractDateFolder(media.dateTime)
                ?: parseHttpDateFolder(resp.header("Last-Modified"))
                ?: media.dateFolder()
            val relativeDir = "${Environment.DIRECTORY_DCIM}/YiCam/$typeFolder/$dateFolder"

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val collection = if (media.type == MediaType.PHOTO) {
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                } else {
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, media.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(collection, values)
                    ?: throw IOException("갤러리 파일 생성에 실패했습니다.")
                try {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        copyWithProgress(body.byteStream(), out, total, onProgress)
                    } ?: throw IOException("출력 스트림을 열 수 없습니다.")
                    val doneValues = ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                    context.contentResolver.update(uri, doneValues, null, null)
                } catch (e: Exception) {
                    context.contentResolver.delete(uri, null, null)
                    throw e
                }
                "$relativeDir/${media.name}"
            } else {
                @Suppress("DEPRECATION")
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
                    "YiCam/$typeFolder/$dateFolder"
                )
                dir.mkdirs()
                val outFile = File(dir, media.name)
                FileOutputStream(outFile).use { out ->
                    copyWithProgress(body.byteStream(), out, total, onProgress)
                }
                outFile.absolutePath
            }
        }
    }

    private fun parseHttpDateFolder(lastModified: String?): String? {
        if (lastModified.isNullOrBlank()) return null
        return runCatching {
            val zdt = java.time.ZonedDateTime.parse(
                lastModified.trim(),
                java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
            )
            zdt.toLocalDate().format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE)
        }.getOrNull()
    }

    private fun copyWithProgress(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        totalBytes: Long,
        onProgress: (Float) -> Unit
    ) {
        val buf = ByteArray(32 * 1024)
        var copied = 0L
        var lastReported = -1f
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            output.write(buf, 0, read)
            copied += read
            if (totalBytes > 0L) {
                val p = (copied.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                if (p - lastReported >= 0.02f || p >= 1f) {
                    lastReported = p
                    onProgress(p)
                }
            }
        }
        onProgress(1f)
    }
}
