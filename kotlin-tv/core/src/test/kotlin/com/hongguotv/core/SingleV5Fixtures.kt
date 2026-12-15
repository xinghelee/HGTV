// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/** True for the personal build's single-episode v5 stack (tt-ok UA), not upstream's current-app model. */
internal fun isSingleV5(request: Request) =
    request.url.encodedPath in setOf("/novel/player/video_model/v1/", "/novel/player/video_detail/v1/",
        "/reading/bookapi/search/tab/v") &&
        request.header("User-Agent").orEmpty().contains("tt-ok")

/** Answers a v5 request with 200 + 0 bytes so fixtures exercise upstream's own routes. */
internal fun singleV5Empty(request: Request): Response? =
    if (!isSingleV5(request)) null
    else Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        .body("".toResponseBody()).build()
