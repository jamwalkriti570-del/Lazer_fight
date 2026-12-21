# LaserTag 3D guns + physics

Files (package `com.example.lasertag`):

- `GunModels.kt`: 5 guns (PISTOL, RIFLE, SNIPER, SHOTGUN, LASER), built from boxes. Edit the numbers to change shape or feel.
- `GunPhysics.kt`: fire rate, ammo, reload, recoil spring, `HitScan` hit detection.
- `GunView.kt`: custom View that draws the 3D gun, muzzle flash and bullet tracers. No extra libraries.
- `preview.png`: how the guns look.

## 1. Copy
Put the 3 `.kt` files in `app/src/main/java/com/example/lasertag/`.
Your existing `Weapon` class is not touched (new classes are `GunSpec`, `GunPart`, `GunPhysics`, `GunView`).

## 2. Layout
Add `GunView` above the camera preview and below your buttons:

```xml
<com.example.lasertag.GunView
    android:id="@+id/gunView"
    android:layout_width="match_parent"
    android:layout_height="match_parent" />
```

## 3. MainActivity
```kotlin
val gun = findViewById<GunView>(R.id.gunView)

// fire button (hold = auto fire for rifle/laser)
fireButton.setOnTouchListener { _, e ->
    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> gun.pullTrigger()
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> gun.releaseTrigger()
    }
    true
}
reloadButton.setOnClickListener { gun.reload() }
switchButton.setOnClickListener { gun.nextGun() }      // or gun.setGun(GunModels.SNIPER)

// hits: build targets from your Peer / pose detection (screen px)
gun.onShot = { shot ->
    val targets = listOf(HitTarget(id = 1, x = enemyX, y = enemyY, radius = 120f))
    for (pt in shot.aimPoints) {
        val hit = HitScan.hit(pt.x, pt.y, targets) ?: continue
        val dmg = HitScan.damage(shot.spec, hit, pt.x, pt.y)
        // apply dmg to hit.id, send over network, play sound, vibrate...
    }
}
```

## Tuning
- Gun too big or small: change `scale` in `GunModels.kt`.
- Position on screen: `ox`, `oy` in `GunView.prepare()`.
- Recoil: `recoilKick` (push back) and `recoilPitch` (muzzle climb) per gun; spring stiffness `k` and damping `c` in `GunPhysics.update()`.
- Aim error on screen: `pxPerDegree` (default is view height / 60).
- Hide the ammo text: `gun.showAmmo = false`.

Not compiled here (no Android SDK in my sandbox), so if Android Studio shows any error, send me the message and I will fix it.
