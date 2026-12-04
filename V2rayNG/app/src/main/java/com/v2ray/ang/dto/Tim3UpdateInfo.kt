package com.v2ray.ang.dto

import com.google.gson.annotations.SerializedName

/**
 * TIM3Ray: the latest release as served by version.json from the owner's Cloudflare Worker.
 * [apk] maps an Android ABI (e.g. "arm64-v8a") to the APK download URL on the owner's R2 bucket.
 */
data class Tim3UpdateInfo(
    @SerializedName("version") val version: String? = null,
    @SerializedName("notes") val notes: String? = null,
    @SerializedName("apk") val apk: Map<String, String>? = null,
    /** One APK for every phone. Used when [apk] has no entry for this device. */
    @SerializedName("url") val url: String? = null,
)
