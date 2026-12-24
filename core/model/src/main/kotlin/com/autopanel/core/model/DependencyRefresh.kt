package com.autopanel.core.model

import kotlinx.serialization.Serializable

@Serializable
data class DependencyRefresh(val id: String, val type: String, val state: String) {
    val running get() = state == "running"
}
