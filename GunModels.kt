package com.example.lasertag

// AUTO-GENERATED guns. Edit numbers freely (x = right, y = up, z = toward the muzzle).

/** One box of a gun, in gun-local units. */
class GunPart(val cx: Float, val cy: Float, val cz: Float, val sx: Float, val sy: Float, val sz: Float, val color: Int)

/** Everything about one gun: model + feel. */
class GunSpec(
    val name: String,
    val parts: List<GunPart>,
    val muzzleX: Float, val muzzleY: Float, val muzzleZ: Float,
    val scale: Float,
    val fireRateRpm: Float,
    val magSize: Int,
    val reloadSec: Float,
    val recoilKick: Float,   // backward impulse (bigger = harder push)
    val recoilPitch: Float,  // muzzle climb impulse, degrees/sec
    val spread: Float,       // random aim error, degrees
    val damage: Int,         // per pellet
    val auto: Boolean,       // hold to keep firing
    val pellets: Int,
    val bulletColor: Int
)

object GunModels {
    private val DARK = 0xFF2B2E33.toInt()
    private val MID = 0xFF4A4F57.toInt()
    private val LIGHT = 0xFF8A929C.toInt()
    private val BLACK = 0xFF15171A.toInt()
    private val WOOD = 0xFF6B4A2B.toInt()
    private val CYAN = 0xFF19E6FF.toInt()
    private val PINK = 0xFFFF3DCB.toInt()
    private val ORANGE = 0xFFFF8A1F.toInt()
    private val WHITE = 0xFFDDE3EA.toInt()
    private fun p(cx: Float, cy: Float, cz: Float, sx: Float, sy: Float, sz: Float, c: Int) = GunPart(cx, cy, cz, sx, sy, sz, c)

    val PISTOL = GunSpec(
        name = "PISTOL",
        parts = listOf(
            p(0.0f, 0.14f, 0.15f, 0.17f, 0.18f, 1.05f, MID),
            p(0.0f, -0.02f, 0.1f, 0.15f, 0.14f, 0.95f, DARK),
            p(0.0f, 0.14f, 0.72f, 0.09f, 0.09f, 0.18f, BLACK),
            p(0.0f, -0.38f, -0.22f, 0.17f, 0.58f, 0.26f, BLACK),
            p(0.0f, -0.14f, 0.12f, 0.06f, 0.06f, 0.3f, DARK),
            p(0.0f, 0.27f, -0.28f, 0.05f, 0.05f, 0.06f, LIGHT),
            p(0.0f, 0.27f, 0.55f, 0.03f, 0.05f, 0.04f, LIGHT)
        ),
        muzzleX = 0.0f, muzzleY = 0.14f, muzzleZ = 0.82f,
        scale = 1.3f, fireRateRpm = 360.0f, magSize = 12, reloadSec = 1.1f,
        recoilKick = 2.8f, recoilPitch = 90.0f, spread = 0.8f, damage = 15,
        auto = false, pellets = 1, bulletColor = 0xFFFFD84A.toInt()
    )

    val RIFLE = GunSpec(
        name = "RIFLE",
        parts = listOf(
            p(0.0f, 0.0f, 0.0f, 0.22f, 0.24f, 1.2f, DARK),
            p(0.0f, -0.01f, 0.85f, 0.26f, 0.2f, 0.6f, MID),
            p(0.0f, 0.04f, 1.45f, 0.07f, 0.07f, 0.6f, BLACK),
            p(0.0f, 0.04f, 1.8f, 0.11f, 0.11f, 0.12f, DARK),
            p(0.0f, -0.06f, -0.95f, 0.2f, 0.3f, 0.7f, MID),
            p(0.0f, -0.32f, -0.3f, 0.15f, 0.42f, 0.18f, BLACK),
            p(0.0f, -0.36f, 0.2f, 0.15f, 0.5f, 0.22f, DARK),
            p(0.0f, 0.19f, 0.1f, 0.08f, 0.1f, 0.7f, LIGHT),
            p(0.115f, 0.03f, 0.2f, 0.01f, 0.05f, 0.5f, ORANGE),
            p(-0.115f, 0.03f, 0.2f, 0.01f, 0.05f, 0.5f, ORANGE)
        ),
        muzzleX = 0.0f, muzzleY = 0.04f, muzzleZ = 1.86f,
        scale = 0.62f, fireRateRpm = 600.0f, magSize = 30, reloadSec = 1.8f,
        recoilKick = 1.6f, recoilPitch = 45.0f, spread = 1.6f, damage = 10,
        auto = true, pellets = 1, bulletColor = 0xFFFFB347.toInt()
    )

    val SNIPER = GunSpec(
        name = "SNIPER",
        parts = listOf(
            p(0.0f, 0.0f, 0.0f, 0.2f, 0.22f, 1.3f, DARK),
            p(0.0f, 0.04f, 1.8f, 0.08f, 0.08f, 1.6f, BLACK),
            p(0.0f, 0.04f, 2.7f, 0.12f, 0.12f, 0.2f, DARK),
            p(0.0f, -0.08f, -1.1f, 0.22f, 0.34f, 0.9f, WOOD),
            p(0.0f, 0.13f, -1.05f, 0.2f, 0.1f, 0.5f, WOOD),
            p(0.0f, -0.3f, -0.4f, 0.14f, 0.4f, 0.18f, BLACK),
            p(0.0f, -0.2f, 0.2f, 0.14f, 0.3f, 0.3f, DARK),
            p(0.0f, 0.3f, 0.15f, 0.16f, 0.16f, 0.9f, BLACK),
            p(0.0f, 0.3f, 0.7f, 0.22f, 0.22f, 0.15f, MID),
            p(0.0f, 0.3f, -0.35f, 0.2f, 0.2f, 0.12f, MID),
            p(0.0f, 0.2f, 0.15f, 0.08f, 0.1f, 0.3f, LIGHT)
        ),
        muzzleX = 0.0f, muzzleY = 0.04f, muzzleZ = 2.8f,
        scale = 0.5f, fireRateRpm = 55.0f, magSize = 5, reloadSec = 2.4f,
        recoilKick = 6.0f, recoilPitch = 160.0f, spread = 0.1f, damage = 80,
        auto = false, pellets = 1, bulletColor = 0xFFFFFFFF.toInt()
    )

    val SHOTGUN = GunSpec(
        name = "SHOTGUN",
        parts = listOf(
            p(0.0f, 0.0f, 0.0f, 0.24f, 0.26f, 0.9f, DARK),
            p(0.0f, 0.07f, 1.1f, 0.13f, 0.13f, 1.3f, MID),
            p(0.0f, -0.1f, 1.0f, 0.1f, 0.1f, 1.1f, DARK),
            p(0.0f, -0.1f, 0.75f, 0.22f, 0.17f, 0.5f, WOOD),
            p(0.0f, -0.08f, -0.85f, 0.2f, 0.34f, 0.75f, WOOD),
            p(0.0f, -0.3f, -0.3f, 0.15f, 0.4f, 0.18f, BLACK),
            p(0.0f, 0.07f, 1.8f, 0.17f, 0.17f, 0.08f, BLACK),
            p(0.0f, 0.16f, 1.6f, 0.03f, 0.04f, 0.04f, ORANGE)
        ),
        muzzleX = 0.0f, muzzleY = 0.07f, muzzleZ = 1.85f,
        scale = 0.6f, fireRateRpm = 75.0f, magSize = 6, reloadSec = 2.2f,
        recoilKick = 5.5f, recoilPitch = 140.0f, spread = 5.0f, damage = 12,
        auto = false, pellets = 8, bulletColor = 0xFFFF8A1F.toInt()
    )

    val LASER = GunSpec(
        name = "LASER",
        parts = listOf(
            p(0.0f, 0.0f, 0.0f, 0.26f, 0.26f, 1.1f, WHITE),
            p(0.0f, 0.14f, 0.0f, 0.1f, 0.03f, 0.9f, CYAN),
            p(0.0f, 0.02f, 0.95f, 0.14f, 0.14f, 0.5f, DARK),
            p(0.0f, 0.02f, 1.0f, 0.2f, 0.2f, 0.07f, CYAN),
            p(0.0f, 0.02f, 1.2f, 0.2f, 0.2f, 0.07f, CYAN),
            p(0.0f, 0.02f, 1.28f, 0.08f, 0.08f, 0.1f, PINK),
            p(0.0f, 0.0f, -0.7f, 0.3f, 0.3f, 0.4f, DARK),
            p(0.0f, 0.0f, -0.7f, 0.32f, 0.06f, 0.2f, CYAN),
            p(0.0f, -0.32f, -0.2f, 0.16f, 0.42f, 0.2f, DARK),
            p(0.0f, 0.22f, 0.3f, 0.05f, 0.12f, 0.5f, PINK)
        ),
        muzzleX = 0.0f, muzzleY = 0.02f, muzzleZ = 1.38f,
        scale = 0.7f, fireRateRpm = 480.0f, magSize = 40, reloadSec = 1.5f,
        recoilKick = 0.5f, recoilPitch = 12.0f, spread = 0.6f, damage = 9,
        auto = true, pellets = 1, bulletColor = 0xFF19E6FF.toInt()
    )

    val ALL: List<GunSpec> = listOf(PISTOL, RIFLE, SNIPER, SHOTGUN, LASER)
}
