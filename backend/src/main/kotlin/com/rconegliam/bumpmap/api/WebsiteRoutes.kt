package com.rconegliam.bumpmap.api

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.http.content.resolveResource
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

internal class AdSense private constructor(val client: String, val slot: String?) {
    val adsTxt get() = "google.com, ${client.removePrefix("ca-")}, DIRECT, f08c0fe4b0b8c3f0\n"

    val script get() = """
        <script async src="https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js?client=$client" crossorigin="anonymous"></script>
    """.trimIndent()

    val placement get() = """
        <aside class="public-ad" data-label="advertisement" aria-label="Publicidade">
            <span data-text="advertisement">Publicidade</span>
            ${slot?.let { """
                <ins class="adsbygoogle" data-ad-client="$client" data-ad-slot="$it"
                     data-ad-format="auto" data-full-width-responsive="true"></ins>
                <script>(window.adsbygoogle = window.adsbygoogle || []).push({});</script>
            """.trimIndent() }.orEmpty()}
        </aside>
    """.trimIndent()

    companion object {
        fun fromEnvironment(env: Map<String, String>): AdSense? {
            val client = env["BUMPMAP_ADSENSE_CLIENT"]?.takeIf(String::isNotBlank) ?: return null
            val slot = env["BUMPMAP_ADSENSE_SLOT"]?.takeIf(String::isNotBlank)
            require(Regex("ca-pub-[0-9]{16}").matches(client)) { "Invalid BUMPMAP_ADSENSE_CLIENT" }
            require(slot == null || Regex("[0-9]{10}").matches(slot)) { "Invalid BUMPMAP_ADSENSE_SLOT" }
            return AdSense(client, slot)
        }
    }
}

internal fun Route.websiteRoutes(adSense: AdSense? = null) {
    get("/") {
        if (adSense == null) {
            call.respondWebsiteResource("web/index.html")
        } else {
            val template = call.application.environment.classLoader.getResourceAsStream("web/index.html")
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            if (template == null) {
                call.respond(HttpStatusCode.NotFound)
            } else {
                call.response.header("X-Content-Type-Options", "nosniff")
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(template.replace("<!-- adsense-script -->", adSense.script)
                    .replace("<!-- adsense-placement -->", adSense.placement), ContentType.Text.Html)
            }
        }
    }
    get("/ads.txt") {
        if (adSense == null) call.respond(HttpStatusCode.NotFound)
        else call.respondText(adSense.adsTxt, ContentType.Text.Plain)
    }
    get("/privacidade") {
        call.respondWebsiteResource("web/privacy.html")
    }
    get("/painel") {
        call.respondWebsiteResource("web/dashboard.html")
    }
    get("/painel/relatorio") {
        call.respondWebsiteResource("web/dashboard.html")
    }
    get("/assets/{path...}") {
        val segments = call.parameters.getAll("path").orEmpty()
        if (segments.isEmpty() || segments.any { segment ->
            segment.isBlank() || segment == "." || segment == ".." ||
                segment.any { it == '/' || it == '\\' || it.isISOControl() }
        }) {
            call.respond(HttpStatusCode.NotFound)
            return@get
        }
        call.respondWebsiteResource("web/assets/${segments.joinToString("/")}")
    }
}

private suspend fun ApplicationCall.respondWebsiteResource(path: String) {
    val content = resolveResource(path)
    if (content == null) {
        respond(HttpStatusCode.NotFound)
    } else {
        response.header("X-Content-Type-Options", "nosniff")
        // Without this, Cloudflare serves the previous styles and scripts for hours after a deploy.
        response.header(HttpHeaders.CacheControl, "no-cache")
        respond(content)
    }
}
