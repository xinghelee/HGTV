// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import okhttp3.Request

/** True for the personal build's single-episode v5 stack (tt-ok UA), not upstream's current-app model. */
internal fun isSingleV5(request: Request) =
    request.url.encodedPath in setOf("/novel/player/video_model/v1/", "/novel/player/video_detail/v1/",
        "/reading/bookapi/search/tab/v") &&
        request.header("User-Agent").orEmpty().contains("tt-ok")

/** An empty 200 answer: the personal v5 stack then falls back to upstream's routes. */
internal fun singleV5Empty(request: Request): okhttp3.Response =
    okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("v5")
        .body(okhttp3.ResponseBody.Companion.run { "".toByteArray().toResponseBody() }).build()
