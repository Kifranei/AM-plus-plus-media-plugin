package dev.kifranei.ampp.media

import org.junit.Assert.assertEquals
import org.junit.Test

class HdCoverDiagTest {
    @Test fun urlSizeSegmentExtractsOnlySize() {
        assertEquals("1440x1440cc", HdCoverIntegration.urlSizeSegment(
            "https://is1-ssl.mzstatic.com/image/thumb/Music/abc/1440x1440cc.jpg?token=example"))
        assertEquals("600x600bb", HdCoverIntegration.urlSizeSegment(
            "https://example.com/a/600x600bb.png"))
        assertEquals("{w}x{h}template", HdCoverIntegration.urlSizeSegment(
            "https://example.com/a/{w}x{h}{c}.jpg"))
        assertEquals("none", HdCoverIntegration.urlSizeSegment(null))
        assertEquals("unknown", HdCoverIntegration.urlSizeSegment("https://example.com/a.jpg"))
    }
}
