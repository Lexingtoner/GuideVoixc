package com.guidevoice.domain.model

data class DetectedObstacle(
    val id: String,
    val label: String,
    val confidence: Float,
    val distanceMeters: Float,
    val position: Position,
    val severity: Severity,
    val boundingBox: BoundingBox
) {
    enum class Position { LEFT, CENTER, RIGHT }
    enum class Severity { INFO, WARNING, DANGER }

    data class BoundingBox(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    )
}
