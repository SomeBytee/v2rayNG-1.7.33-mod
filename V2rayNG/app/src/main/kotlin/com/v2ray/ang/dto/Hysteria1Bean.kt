package com.v2ray.ang.dto

/** JSON config handed to the libhysteria1 sidecar (argv[1] file). */
data class Hysteria1Bean(
    val listen: String,
    val server: String,
    val port: Int,
    val auth: String? = null,
    val peer: String? = null,
    val insecure: Boolean? = null,
    val upMbps: Int? = null,
    val downMbps: Int? = null,
    val obfs: String? = null,
    val alpn: List<String>? = null,
    val protocol: String? = null
)
