package com.vlogcam.app.data

/** Every option the user can change. Enums carry their own UI labels so the settings screen stays declarative. */

enum class VideoResolution(val label: String, val width: Int, val height: Int) {
    UHD("4K", 3840, 2160),
    FHD("1080p", 1920, 1080),
    HD("720p", 1280, 720),
}

enum class FrameRate(val label: String, val fps: Int) {
    FPS_24("24", 24),
    FPS_30("30", 30),
    FPS_60("60", 60),
}

enum class Bitrate(val label: String, val description: String) {
    STANDARD("Standard", "Phone default. Smallest files."),
    HIGH("High", "Roughly double the detail retention in motion."),
    MAX("Max", "As much as the encoder allows. Best for grading."),
}

enum class Stabilization(val label: String, val description: String) {
    OFF("Off", "No electronic stabilisation. Widest field of view."),
    STANDARD("Standard", "Smooths handheld walking shots with a small crop."),
    ENHANCED("Active", "Strongest smoothing, also applied to the viewfinder. Larger crop."),
}

/** How much of the phone's image pipeline is applied to frames. */
enum class Processing(val label: String, val description: String) {
    PIXEL(
        "Pixel",
        "Google's full pipeline: high-quality noise reduction, sharpening and multi-frame HDR / Night photos when available.",
    ),
    NATURAL(
        "Natural",
        "Light noise reduction, sharpening off. Keeps fine texture and a more film-like look.",
    ),
    OFF(
        "Off",
        "Noise reduction and sharpening disabled. Closest to what the sensor sees – best for editing.",
    ),
}

enum class PhotoFormat(val label: String, val description: String) {
    JPEG("JPEG", "Most compatible."),
    ULTRA_HDR("Ultra HDR", "JPEG with an HDR gain map – brighter highlights on HDR screens."),
    RAW_JPEG("RAW + JPEG", "Unprocessed DNG plus a JPEG. Maximum editing latitude."),
}

enum class PhotoResolution(val label: String, val description: String) {
    MAX("Maximum", "Largest image the sensor offers to apps."),
    STANDARD("Standard", "Faster capture, smaller files."),
}

enum class CaptureMode { VIDEO, PHOTO }

enum class FlashMode { OFF, AUTO, ON }

data class VlogSettings(
    // Video
    val resolution: VideoResolution = VideoResolution.UHD,
    val frameRate: FrameRate = FrameRate.FPS_30,
    val hdrVideo: Boolean = true,
    val bitrate: Bitrate = Bitrate.HIGH,
    val stabilization: Stabilization = Stabilization.STANDARD,
    val opticalStabilization: Boolean = true,
    val recordAudio: Boolean = true,
    // Photo
    val photoFormat: PhotoFormat = PhotoFormat.ULTRA_HDR,
    val photoResolution: PhotoResolution = PhotoResolution.MAX,
    // Image
    val processing: Processing = Processing.NATURAL,
    // Display
    val showGrid: Boolean = true,
    val mirrorFrontCamera: Boolean = false,
    val showLevel: Boolean = true,
)
