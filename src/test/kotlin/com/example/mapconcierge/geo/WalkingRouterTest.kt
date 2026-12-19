package com.example.mapconcierge.geo

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test

class WalkingRouterTest {

    @Test
    fun `精度 1e6 の polyline を lon-lat 列に戻せる`() {
        // Google の polyline 例を精度 1e6 で読むと座標が 1/10 になる
        val pts = WalkingRouter.decodePolyline6("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        assertThat(pts).hasSize(3)
        assertThat(pts[0][1]).isCloseTo(3.85, within(1e-9))
        assertThat(pts[0][0]).isCloseTo(-12.02, within(1e-9))
        assertThat(pts[2][1]).isCloseTo(4.3252, within(1e-9))
    }

    @Test
    fun `Valhalla を使わないときは直線でつなぎ距離を見積もる`() {
        val router = WalkingRouter(valhallaEnabled = false, valhallaUrl = "http://localhost")
        val r = router.route(listOf(listOf(139.7765, 35.7134), listOf(139.7958, 35.7148)))
        assertThat(r.routing).isEqualTo("straight-line")
        assertThat(r.legs).hasSize(1)
        assertThat(r.legs.first().minutes).isBetween(20, 35)
    }
}
