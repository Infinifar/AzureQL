package com.autopanel.core.model

import kotlinx.serialization.Serializable

@Serializable
data class DependencyRefresh(
    val id: String,
    val type: String,
    val state: String,
    @kotlinx.serialization.Transient val resumed: Boolean = false
) {
    val running get() = state == "running"
}
