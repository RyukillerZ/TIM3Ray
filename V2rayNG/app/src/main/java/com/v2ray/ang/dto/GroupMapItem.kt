package com.v2ray.ang.dto

import com.v2ray.ang.dto.entities.SubscriptionUsageInfo

data class GroupMapItem(
    var id: String,
    var remarks: String,
    val usageInfo: SubscriptionUsageInfo? = null,
    /** TIM3Ray: a subscription group (has a URL); its updates replace its configs. */
    val hasUrl: Boolean = false,
)