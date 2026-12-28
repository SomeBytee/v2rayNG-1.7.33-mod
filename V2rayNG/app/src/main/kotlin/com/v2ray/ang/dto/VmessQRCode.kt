package com.v2ray.ang.dto

data class VmessQRCode(var v: String = "",
                       var ps: String = "",
                       var add: String = "",
                       var port: String = "",
                       var id: String = "",
                       var aid: String = "0",
                       var scy: String = "",
                       var net: String = "",
                       var type: String = "",
                       var host: String = "",
                       var path: String = "",
                       var tls: String = "",
                       var sni: String = "",
                       var alpn: String = "",
                       // Mod2: uTLS fingerprint + Reality fields (non-standard
                       // QR keys, round-tripped by this app; ignored elsewhere)
                       var fp: String = "",
                       var pbk: String = "",
                       var sid: String = "",
                       var spx: String = "")