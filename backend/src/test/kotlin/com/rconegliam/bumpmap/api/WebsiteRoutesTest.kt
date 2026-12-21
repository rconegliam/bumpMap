package com.rconegliam.bumpmap.api

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.net.URLClassLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebsiteRoutesTest {
    @Test
    fun servesPublicBundledHtmlAndNestedAssetsWithTheirMediaTypes() {
        val root = checkNotNull(javaClass.classLoader.getResource("website-fixture/"))
        URLClassLoader(arrayOf(root), null).use { fixtureLoader ->
            testApplication {
                environment { classLoader = fixtureLoader }
                application { routing { websiteRoutes() } }

                val index = client.get("/")
                assertEquals(HttpStatusCode.OK, index.status)
                assertEquals(ContentType.Text.Html, index.contentType()?.withoutParameters())
                assertTrue(index.bodyAsText().contains("<title>Map fixture</title>"))

                val css = client.get("/assets/nested/map.css")
                assertEquals(HttpStatusCode.OK, css.status)
                assertEquals(ContentType.Text.CSS, css.contentType()?.withoutParameters())
                assertEquals("body { color: black; }", css.bodyAsText().trim())
                assertEquals("nosniff", css.headers["X-Content-Type-Options"])
                assertEquals("no-cache", css.headers["Cache-Control"])

                for (path in listOf(
                    "/assets", "/assets/missing.js", "/assets/nested", "/assets/%2e%2e/index.html",
                    "/assets/..%2Findex.html", "/assets/..%5Cindex.html", "/index.html",
                )) {
                    assertEquals(HttpStatusCode.NotFound, client.get(path).status, path)
                }
            }
        }
    }

    @Test
    fun adsAreDisabledByDefaultAndPrivacyIsPublic() = testApplication {
        application { routing { websiteRoutes() } }
        val index = client.get("/").bodyAsText()
        assertFalse("adsbygoogle" in index)
        assertFalse("class=\"public-ad\"" in index)
        assertTrue("href=\"/privacidade\"" in index)
        assertEquals(HttpStatusCode.NotFound, client.get("/ads.txt").status)
        val policy = client.get("/privacidade")
        assertEquals(HttpStatusCode.OK, policy.status)
        val body = policy.bodyAsText()
        assertTrue("Google AdSense" in body && "LGPD" in body && "lang=\"en\"" in body)
    }

    @Test
    fun servesTheConfiguredResponsiveUnitAndSellerRecordOnlyOnPublicRoutes() = testApplication {
        val publisher = "ca-pub-0000000000000000"
        val configuration = AdSense.fromEnvironment(mapOf("BUMPMAP_ADSENSE_CLIENT" to publisher, "BUMPMAP_ADSENSE_SLOT" to "0000000000"))
        application { routing { websiteRoutes(configuration) } }
        val index = client.get("/")
        assertEquals(HttpStatusCode.OK, index.status)
        val html = index.bodyAsText()
        assertTrue("adsbygoogle.js?client=$publisher" in html)
        assertTrue("data-ad-slot=\"0000000000\"" in html)
        assertTrue("data-full-width-responsive=\"true\"" in html)
        for (path in listOf("/painel", "/painel/relatorio", "/privacidade")) {
            val response = client.get(path)
            assertEquals(HttpStatusCode.OK, response.status)
            assertFalse("adsbygoogle" in response.bodyAsText(), path)
        }
        val seller = client.get("/ads.txt")
        assertEquals(ContentType.Text.Plain, seller.contentType()?.withoutParameters())
        assertEquals("google.com, pub-0000000000000000, DIRECT, f08c0fe4b0b8c3f0\n", seller.bodyAsText())
    }

    @Test
    fun rejectsMalformedAdIdentifiers() {
        assertFailsWith<IllegalArgumentException> { AdSense.fromEnvironment(mapOf("BUMPMAP_ADSENSE_CLIENT" to "invalid")) }
        assertFailsWith<IllegalArgumentException> {
            AdSense.fromEnvironment(mapOf("BUMPMAP_ADSENSE_CLIENT" to "ca-pub-0000000000000000", "BUMPMAP_ADSENSE_SLOT" to "invalid"))
        }
    }

    @Test
    fun missingBundledWebsiteReturnsNotFound() {
        URLClassLoader(emptyArray(), null).use { emptyLoader ->
            testApplication {
                environment { classLoader = emptyLoader }
                application { routing { websiteRoutes() } }
                assertEquals(HttpStatusCode.NotFound, client.get("/").status)
            }
        }
    }
}
