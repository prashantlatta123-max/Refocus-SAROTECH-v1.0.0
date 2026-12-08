package com.sarotech.refocus.engine

enum class EditorTab(val title: String) {
    APERTURE("Aperture"),
    LENS("Lens"),
    BRUSH("Brush"),
    ZONE("Zone"),
    FILM("Film"),
    ENHANCE("AI")
}

enum class LensProfile(val id: Int, val label: String, val subtitle: String) {
    NATURAL_50(0, "50mm f/1.4", "Natural Optical"),
    PORTRAIT_85(1, "85mm f/1.2", "Creamy Portrait"),
    ZEISS_PLANAR(2, "ZEISS 50", "Micro-Contrast"),
    SWIRLY_35(3, "Helios 35", "Swirly Vintage")
}

enum class BladeShape(val id: Int, val label: String) {
    CIRCLE(0, "Circle"),
    HEX_6(1, "6-Blade"),
    OCT_8(2, "8-Blade")
}

enum class EnhanceMode(val label: String) {
    NATURAL_RESTORE("Natural Restore"),
    HD_UPSCALE_2X("HD 2x Upscale"),
    CLARITY_BOOST("Clarity Boost")
}

data class GradeParams(
    val exposure: Float = 0f,
    val contrast: Float = 0f,
    val warmth: Float = 0f,
    val saturation: Float = 0f
)

data class RefocusParams(
    val focusX: Float = 0.5f,
    val focusY: Float = 0.45f,
    val focusDepth: Float = 0.85f,
    val fStopIndex: Int = 1,
    val lensProfile: LensProfile = LensProfile.NATURAL_50,
    val bladeShape: BladeShape = BladeShape.CIRCLE,
    val highlightBloom: Float = 0.35f,
    val catsEye: Float = 0.25f,
    val foregroundBlur: Boolean = true,
    val fgGrade: GradeParams = GradeParams(),
    val bgGrade: GradeParams = GradeParams(),
    val filmGrain: Float = 0.12f,
    val vignette: Float = 0.22f,
    val halation: Float = 0.10f,
    val clarity: Float = 0.15f,
    val showDepthMap: Boolean = false
) {
    companion object {
        val F_STOPS = listOf(1.4f, 1.8f, 2.0f, 2.8f, 4.0f, 5.6f, 8.0f, 11f, 16f)
    }

    val currentFStop: Float get() = F_STOPS[fStopIndex.coerceIn(0, F_STOPS.lastIndex)]
}
