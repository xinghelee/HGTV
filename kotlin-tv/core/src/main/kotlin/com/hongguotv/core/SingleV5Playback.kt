// SPDX-License-Identifier: GPL-3.0-only
// Single-episode v5 player protocol, ported from qq294716498/HongguoTV-Phone-TV-NoAds
// fac3eed (native/core/provider_hongguo_single_v5.go): v5 Medusa with zero flags plus
// Gorgon(flags 0/0, sdk 0x040a0300) / Argus / Ladon on POST /novel/player/video_model/v1/.
package com.hongguotv.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.bouncycastle.crypto.digests.SM3Digest
import org.json.JSONObject

internal object SingleV5Playback {
    const val HOST = "api5-normal-sinfonlinea.fqnovel.com"
    private const val PATH = "/novel/player/video_model/v1/"
    private const val UA =
        "com.phoenix.read/73932 (Linux; U; Android 12; zh_CN_#Hans; PGT-AN10; Build/V417IR;tt-ok/3.12.13.20)"
    private val random = SecureRandom()

    data class Result(val code: Int, val body: String)

    fun query(device: Map<String, String>): Map<String, String> = sortedMapOf(
        "aid" to "8662", "app_name" to "novelread",
        "version_code" to "74332", "manifest_version_code" to "74332", "update_version_code" to "74332",
        "version_name" to "7.4.3.32", "channel" to "vivo_8662_64", "device_platform" to "android",
        "os" to "android", "ssmix" to "a", "device_type" to "PGT-AN10", "device_brand" to "HONOR",
        "language" to "zh", "os_api" to "31", "os_version" to "12", "resolution" to "1920*1080",
        "dpi" to "280", "ac" to "wifi", "host_abi" to "arm64-v8a", "dragon_device_type" to "phone",
        "pv_player" to "74332", "compliance_status" to "0", "need_personal_recommend" to "1",
        "player_so_load" to "1", "is_android_pad_screen" to "0", "rom_version" to "V417IR+release-keys",
        "iid" to device.getValue("iid"), "cdid" to device.getValue("cdid"),
        "device_id" to device.getValue("device_id"),
    ).apply { device["klink_egdi"]?.takeIf { it.isNotEmpty() }?.let { put("klink_egdi", it) } }

    fun fetch(id: String, device: Map<String, String>, http: OkHttpClient, host: String = HOST, now: Long = System.currentTimeMillis()): Result {
        require(id.matches(Regex("[0-9]{1,30}")))
        val payload = """{"biz_param":{"detail_page_version":0,"device_level":1,"need_all_video_definition":true,"need_mp4_align":false,"use_os_player":false,"use_server_dns":false,"video_platform":3},"video_id":"$id"}"""
        val body = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(payload.toByteArray(Charsets.UTF_8)) }
        }.toByteArray()
        val values = query(device) + ("_rticket" to now.toString())
        val base = "https://$host$PATH"
        val url = base.toHttpUrl().newBuilder().apply { values.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val signed = MobilePlayback.signer.sign(url.toString(), body, device)
        val signedUrl = signed.url.toHttpUrl()
        val rawQuery = signedUrl.encodedQuery.orEmpty()
        val ts = (now / 1000)
        val nonce = ByteArray(11).also(random::nextBytes)
        val request = Request.Builder().url(signedUrl)
            .header("User-Agent", UA)
            .header("Accept", "application/json")
            .header("Content-Encoding", "gzip")
            .header("X-Ss-Stub", md5(body).hex().uppercase())
            .apply { signed.headers.forEach { (k, v) -> header(k, v) } }
            .header("X-Ss-Req-Ticket", signedUrl.queryParameter("_rticket") ?: now.toString())
            .header("X-Xs-From-Web", "0")
            .header("X-Gorgon", gorgon(rawQuery, body, ts.toInt(), random.nextInt(65536)))
            .header("X-Argus", argus(rawQuery, body, ts, device.getValue("device_id"),
                signedUrl.queryParameter("iid").orEmpty(), "7.4.3.32", random.nextInt().toLong() and 0xffffffffL))
            .header("X-Ladon", ladon(ts, nonce.copyOfRange(2, 6)))
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val transport = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).build()
        RequestScope.ensureActive()
        return RequestScope.execute(transport.newCall(request)) { response ->
            val source = response.body?.source() ?: return@execute Result(response.code, "")
            source.request(2 * 1024 * 1024L + 1)
            if (source.buffer.size > 2 * 1024 * 1024L) throw java.io.IOException("播放信息过大")
            Result(response.code, source.readUtf8())
        }
    }

    /** Signed GET on the same 7.4.3.32 identity and Gorgon/Argus/Ladon stack as [fetch]. */
    fun get(path: String, params: Map<String, String>, device: Map<String, String>, http: OkHttpClient, host: String = HOST, now: Long = System.currentTimeMillis()): Result {
        val values = query(device) + params + ("_rticket" to now.toString())
        val url = "https://$host$path".toHttpUrl().newBuilder().apply { values.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val signed = MobilePlayback.signer.sign(url.toString(), ByteArray(0), device)
        val signedUrl = signed.url.toHttpUrl()
        val rawQuery = signedUrl.encodedQuery.orEmpty()
        val ts = now / 1000
        val nonce = ByteArray(11).also(random::nextBytes)
        val request = Request.Builder().url(signedUrl)
            .header("User-Agent", UA)
            .header("Accept", "application/json")
            .apply { signed.headers.forEach { (k, v) -> header(k, v) } }
            .header("X-Ss-Req-Ticket", signedUrl.queryParameter("_rticket") ?: now.toString())
            .header("X-Xs-From-Web", "0")
            .header("X-Gorgon", gorgon(rawQuery, ByteArray(0), ts.toInt(), random.nextInt(65536)))
            .header("X-Argus", argus(rawQuery, ByteArray(0), ts, device.getValue("device_id"),
                signedUrl.queryParameter("iid").orEmpty(), "7.4.3.32", random.nextInt().toLong() and 0xffffffffL))
            .header("X-Ladon", ladon(ts, nonce.copyOfRange(2, 6)))
            .get()
            .build()
        val transport = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).build()
        RequestScope.ensureActive()
        return RequestScope.execute(transport.newCall(request)) { response ->
            val source = response.body?.source() ?: return@execute Result(response.code, "")
            source.request(4 * 1024 * 1024L + 1)
            if (source.buffer.size > 4 * 1024 * 1024L) throw java.io.IOException("响应过大")
            Result(response.code, source.readUtf8())
        }
    }

    /** Fetches and decodes the single-episode model; null when the server gives nothing usable. */
    fun ladder(id: String, device: Map<String, String>, http: OkHttpClient, now: Long,
               acceptable: (Rendition) -> Boolean = { true }): StreamLadder? {
        val result = fetch(id, device, http, now = now)
        if (result.code != 200 || result.body.isBlank()) return null
        val root = runCatching { JSONObject(result.body) }.getOrNull() ?: return null
        if (root.optInt("code", root.optInt("Code", 0)) != 0) return null
        val data = root.optJSONObject("data") ?: return null
        val model = when (val encoded = data.opt("video_model")) {
            is JSONObject -> encoded
            is String -> runCatching { JSONObject(encoded) }.getOrElse {
                runCatching { JSONObject(String(decode64(encoded.trim()), Charsets.UTF_8)) }.getOrNull()
            }
            else -> data.takeIf { it.optJSONArray("video_list") != null || it.optJSONObject("video_list") != null }
        } ?: return null
        val rows = PlaybackModels.renditions(model)
        val transport = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).build()
        // Rows the TV cannot decode (e.g. bytevc2 only) trigger the App's codec negotiation.
        return runCatching { MobilePlayback.compatibleLadder(model, transport, rows, acceptable) }.getOrNull()
            ?: rows.takeIf { it.isNotEmpty() }?.let(::StreamLadder)
    }

    private fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b)
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun unhex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun le32(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
    private fun be32(v: Int) = ByteBuffer.allocate(4).putInt(v).array()
    private fun le64(v: Long) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array()
    private fun word(b: ByteArray, at: Int) = ByteBuffer.wrap(b, at, 8).order(ByteOrder.LITTLE_ENDIAN).long
    private fun pad(b: ByteArray): ByteArray { val n = 16 - b.size % 16; return b + ByteArray(n) { n.toByte() } }
    private fun sm3(b: ByteArray) = SM3Digest().run { update(b, 0, b.size); ByteArray(32).also { doFinal(it, 0) } }
    private fun b64(b: ByteArray) = java.util.Base64.getEncoder().encodeToString(b)

    /** X-Gorgon 8404 with key/flag bytes 0,0 and sdk code 0x040a0300. */
    fun gorgon(query: String, body: ByteArray, ts: Int, rnd: Int, flags: Pair<Int, Int> = 0 to 0, sdk: Int = 0x040a0300): String {
        val input = md5(query.toByteArray()).copyOf(4) +
            (if (body.isNotEmpty()) md5(body).copyOf(4) else ByteArray(4)) +
            ByteArray(4) + le32(sdk) + be32(ts)
        val key = intArrayOf(0x4a, flags.first, 0x16, (rnd shr 8) and 255, 0x47, 0x6c, flags.second, rnd and 255)
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0..255) { j = (j + s[i] + key[i % 8]) and 255; s[i] = s[j] }
        j = 0
        val out = ByteArray(input.size) { n ->
            val i = n + 1
            j += s[i]
            val y = s[j and 255]
            s[i] = y
            ((input[n].toInt() and 255) xor s[(y + y) and 255]).toByte()
        }
        for (i in out.indices) {
            val o = out[i].toInt() and 255
            val value = ((o shl 4) or (o ushr 4)) and 255
            val next = out[if (i + 1 < out.size) i + 1 else 0].toInt() and 255
            val reversed = Integer.reverse((next xor value) and 255) ushr 24
            out[i] = ((reversed xor 20).inv()).toByte()
        }
        return (unhex("8404") + byteArrayOf(rnd.toByte(), (rnd shr 8).toByte(), flags.first.toByte(), flags.second.toByte()) + out).hex()
    }

    fun ladon(ts: Long, salt: ByteArray): String {
        val ascii = md5(salt + "8662".toByteArray()).hex().toByteArray()
        val queue = java.util.ArrayDeque<Long>()
        queue.add(word(ascii, 16)); queue.add(word(ascii, 24))
        var left = word(ascii, 0)
        var right = word(ascii, 8)
        val keys = LongArray(34)
        for (i in keys.indices) {
            keys[i] = left
            val mixed = (java.lang.Long.rotateRight(right, 8) + left) xor i.toLong()
            queue.add(mixed)
            left = mixed xor java.lang.Long.rotateLeft(left, 3)
            right = queue.removeFirst()
        }
        val data = pad("$ts-1611921764-8662".toByteArray())
        val out = ByteArrayOutputStream().apply { write(salt) }
        for (at in data.indices step 16) {
            var a = word(data, at)
            var b = word(data, at + 8)
            for (k in keys) {
                b = k xor (a + java.lang.Long.rotateRight(b, 8))
                a = b xor java.lang.Long.rotateLeft(a, 3)
            }
            out.write(le64(a)); out.write(le64(b))
        }
        return b64(out.toByteArray())
    }

    private class Proto {
        val out = ByteArrayOutputStream()
        fun uvarint(v: Long) { var n = v; while (n ushr 7 != 0L) { out.write((n.toInt() and 127) or 128); n = n ushr 7 }; out.write(n.toInt()) }
        fun varint(field: Int, v: Long) = apply { uvarint(field * 8L); uvarint(v) }
        fun bytes(field: Int, v: ByteArray) = apply { uvarint(field * 8L + 2); uvarint(v.size.toLong()); out.write(v) }
        fun str(field: Int, v: String) = bytes(field, v.toByteArray())
        fun build(): ByteArray = out.toByteArray()
    }

    fun argus(query: String, body: ByteArray, ts: Long, deviceId: String, iid: String, versionName: String, nonce: Long): String {
        val bodyHash = sm3(if (body.isEmpty()) ByteArray(16) else md5(body))
        val queryHash = sm3(if (query.isEmpty()) ByteArray(16) else query.toByteArray())
        val counters = Proto().varint(1, 1).varint(2, 1).varint(3, 1).varint(7, 0xc792eccc).build()
        val device = Proto().str(1, "NX551J").varint(2, 8196).varint(4, 0x80e0d800).build()
        val message = Proto()
            .varint(1, 1077940818).varint(2, 2).varint(3, nonce)
            .str(4, "8662").str(5, deviceId).str(6, "1611921764").str(7, versionName)
            .str(8, "v04.04.05-ov-android").varint(9, 134744640).bytes(10, ByteArray(8))
            .varint(11, 0).varint(12, (ts shl 1) and 0xffffffffL)
            .bytes(13, bodyHash.copyOf(6)).bytes(14, queryHash.copyOf(6)).bytes(15, counters)
            .str(16, iid).str(20, "none").varint(21, 738).bytes(23, device).varint(25, 2)
            .build()
        val raw = unhex("fc78e0a9657a0c748ce51559903ccf03510e51d3cff232d71343e88a321c5304")
        val rounds = LongArray(72)
        for (i in 0..3) rounds[i] = word(raw, i * 8)
        for (i in 4 until 72) {
            var mixed = java.lang.Long.rotateRight(rounds[i - 1], 3) xor rounds[i - 3]
            mixed = mixed xor java.lang.Long.rotateRight(mixed, 1)
            rounds[i] = rounds[i - 4].inv() xor mixed xor ((0x3dc94c3a046d678bL ushr ((i - 4) % 62)) and 1L) xor 3L
        }
        val data = pad(message)
        for (at in data.indices step 16) {
            var left = word(data, at)
            var right = word(data, at + 8)
            for (round in rounds) {
                val next = left xor (java.lang.Long.rotateLeft(right, 1) and java.lang.Long.rotateLeft(right, 8)) xor
                    java.lang.Long.rotateLeft(right, 2) xor round
                left = right
                right = next
            }
            System.arraycopy(le64(left), 0, data, at, 8)
            System.arraycopy(le64(right), 0, data, at + 8, 8)
        }
        val mask = unhex("f2f7fcfff2f7fcff")
        val tail = unhex("eafb2cfe8568519154")
        val frame = mask + data + tail
        for (i in mask.size until frame.size) frame[i] = (frame[i].toInt() xor mask[i % mask.size].toInt()).toByte()
        frame.reverse()
        val container = pad(frame + byteArrayOf(0x61, 0x6f))
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(unhex("d31e3718288a1027baab59f146a09a9c"), "AES"),
            IvParameterSpec(unhex("ea180a0336ed352fcd24e4d50018ae54")))
        return b64(byteArrayOf(0xf2.toByte(), 0x81.toByte()) + cipher.doFinal(container))
    }
}
