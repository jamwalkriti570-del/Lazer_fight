package com.example.lasertag

import kotlin.math.hypot
import kotlin.random.Random

/**
 * Gun "feel": fire-rate cooldown, ammo, reload timer and a damped-spring recoil.
 * No Android dependencies, so it is easy to test.
 */
class GunPhysics(spec: GunSpec) {

    var spec: GunSpec = spec
        private set

    var ammo: Int = spec.magSize
        private set
    var reloading: Boolean = false
        private set
    /** 0..1 while reloading. */
    var reloadProgress: Float = 0f
        private set

    /** Gun pushed back toward the player (model units). */
    var kick: Float = 0f
        private set
    /** Muzzle climb in degrees. */
    var pitch: Float = 0f
        private set

    private var kickV = 0f
    private var pitchV = 0f
    private var cooldown = 0f
    private var reloadTime = 0f

    fun setSpec(s: GunSpec) {
        spec = s
        ammo = s.magSize
        reloading = false
        reloadProgress = 0f
        reloadTime = 0f
        cooldown = 0f
        kick = 0f; pitch = 0f
        kickV = 0f; pitchV = 0f
    }

    /** Returns true if a shot was actually fired. */
    fun tryFire(): Boolean {
        if (reloading) return false
        if (ammo <= 0) { startReload(); return false }
        if (cooldown > 0f) return false

        ammo--
        cooldown = 60f / spec.fireRateRpm
        val rnd = 0.85f + Random.nextFloat() * 0.3f   // every shot kicks a little differently
        kickV += spec.recoilKick * rnd
        pitchV += spec.recoilPitch * rnd
        if (ammo == 0) startReload()
        return true
    }

    fun startReload() {
        if (reloading || ammo == spec.magSize) return
        reloading = true
        reloadTime = 0f
        reloadProgress = 0f
    }

    fun update(dtRaw: Float) {
        val dt = dtRaw.coerceIn(0f, 0.05f)
        if (cooldown > 0f) cooldown -= dt

        if (reloading) {
            reloadTime += dt
            reloadProgress = (reloadTime / spec.reloadSec).coerceAtMost(1f)
            if (reloadProgress >= 1f) {
                ammo = spec.magSize
                reloading = false
                reloadProgress = 0f
            }
        }

        // Damped spring (semi-implicit Euler, 2 sub-steps for stability).
        val k = 220f      // stiffness: higher = snaps back faster
        val c = 16f       // damping: lower = more wobble
        val h = dt / 2f
        repeat(2) {
            kickV += (-k * kick - c * kickV) * h
            kick += kickV * h
            pitchV += (-k * pitch - c * pitchV) * h
            pitch += pitchV * h
        }
    }
}

/** A thing that can be hit, in screen pixels (e.g. a detected player or a Peer on screen). */
class HitTarget(val id: Int, val x: Float, val y: Float, val radius: Float)

/** Simple, fast hit detection: a shot is a screen point, a target is a circle. */
object HitScan {

    /** Nearest target whose circle contains (x, y), or null. */
    fun hit(x: Float, y: Float, targets: List<HitTarget>): HitTarget? {
        var best: HitTarget? = null
        var bestD = Float.MAX_VALUE
        for (t in targets) {
            val d = hypot(t.x - x, t.y - y)
            if (d <= t.radius && d < bestD) { best = t; bestD = d }
        }
        return best
    }

    /** Full damage in the centre, 60% at the edge. */
    fun damage(spec: GunSpec, t: HitTarget, x: Float, y: Float): Int {
        val edge = (hypot(t.x - x, t.y - y) / t.radius).coerceIn(0f, 1f)
        return (spec.damage * (1f - 0.4f * edge)).toInt().coerceAtLeast(1)
    }
}
