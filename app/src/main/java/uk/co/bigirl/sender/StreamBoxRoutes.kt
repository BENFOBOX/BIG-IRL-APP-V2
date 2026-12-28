package uk.co.bigirl.sender

internal enum class StreamBoxPage(val path: String) {
    RECORDINGS("/recordings/"),
    MONITOR("/"),
}

internal val streamBoxHosts = listOf("192.168.1.27", "100.68.249.56")

internal fun streamBoxUrl(page: StreamBoxPage, host: String): String {
    require(host in streamBoxHosts)
    return "http://$host${page.path}"
}
