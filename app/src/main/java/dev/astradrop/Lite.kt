package dev.astradrop

import android.content.Context
import android.opengl.EGL14
import android.opengl.GLES20

/**
 * Lighter glass for phones whose graphics chip can't keep up with the full look (measured: a
 * Helio G99's Mali-G57 MC2 needs ~16-33 ms of GPU per scrolling frame vs ~6 ms on an Adreno 840).
 *
 * Decided by the GPU's own name (what OpenGL reports as its renderer, read once from a tiny
 * off-screen context and remembered until the system is updated), sorted by a few rules per GPU
 * family rather than a list of phone models. Timing frames was tried first and proved unreliable
 * (shader compiling after an update, idle screens, the tour). Settings → Glass effects overrides it.
 *
 * Lite: plain frosted cards, no live tab-bar blur, one title blur pass, a still wallpaper.
 */
object Lite {
    const val AUTO = 0
    const val FULL = 1
    const val LIGHT = 2

    @Volatile var on = false
        private set

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        on = when (mode(ctx)) {
            FULL -> false
            LIGHT -> true
            else -> isWeak(gpuName(ctx))
        }
    }

    fun mode(ctx: Context): Int = prefs(ctx).getInt("glass_mode", AUTO).coerceIn(AUTO, LIGHT)

    /** Saves the choice; true when the look changes (the screen then needs rebuilding). */
    fun setMode(ctx: Context, m: Int): Boolean {
        prefs(ctx).edit().putInt("glass_mode", m).apply()
        val was = on
        load(ctx)
        return was != on
    }

    /** What Automatic picks on this phone. */
    fun autoIsLight(ctx: Context): Boolean = isWeak(gpuName(ctx))

    /** The GPU's renderer name ("Adreno (TM) 840", "Mali-G57 MC2"); "" if it can't be read. */
    fun gpuName(ctx: Context): String {
        val pr = prefs(ctx)
        val fp = android.os.Build.FINGERPRINT
        if (pr.getString("gpu_fp", null) == fp) return pr.getString("gpu_name", "") ?: ""
        val name = runCatching { queryRenderer() }.getOrNull().orEmpty().trim()
        pr.edit().putString("gpu_fp", fp).putString("gpu_name", name).apply()
        android.util.Log.i("AstraDrop.lite", "gpu \"$name\" weak=${isWeak(name)}")
        return name
    }

    /** A 1×1 off-screen OpenGL ES context, only to ask the driver its name (a few ms, once). */
    private fun queryRenderer(): String? {
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (dpy == EGL14.EGL_NO_DISPLAY) return null
        val ver = IntArray(2)
        if (!EGL14.eglInitialize(dpy, ver, 0, ver, 1)) return null
        try {
            val cfgs = arrayOfNulls<android.opengl.EGLConfig>(1)
            val n = IntArray(1)
            val attrs = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE)
            if (!EGL14.eglChooseConfig(dpy, attrs, 0, cfgs, 0, 1, n, 0) || n[0] < 1) return null
            val cfg = cfgs[0]
            val ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            if (ctx == EGL14.EGL_NO_CONTEXT) return null
            val surf = EGL14.eglCreatePbufferSurface(dpy, cfg, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            try {
                if (surf == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) return null
                return GLES20.glGetString(GLES20.GL_RENDERER)
            } finally {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf)
                EGL14.eglDestroyContext(dpy, ctx)
            }
        } finally {
            EGL14.eglTerminate(dpy)
        }
    }

    /**
     * The rules. Unknown names keep the full look.
     *  Only entry-level chips get the lighter glass (measured: a Mali-G77 MC9 runs the full look at
     *  100-120 fps; a Mali-G57 MC2 can't).
     *  - Adreno (Snapdragon): light below 640 in the 6-series, and the 5-series and older.
     *  - Mali (MediaTek, older Exynos, Tensor): full for Immortalis, the G1 family, G6xx/G7xx/G9xx and
     *    G77/G78; light for the rest (G52, G57, G68, G76, G310, G510…).
     *  - Xclipse (newer Exynos): full.
     *  - PowerVR: light.
     */
    fun isWeak(gpu: String): Boolean {
        val g = gpu.lowercase()
        Regex("adreno\\D*(\\d{3})").find(g)?.let { m ->
            val n = m.groupValues[1].toInt()
            return when (n / 100) {
                6 -> n < 640
                in 7..9 -> false
                else -> true
            }
        }
        if ("immortalis" in g || "xclipse" in g) return false
        if ("mali" in g) {
            if (Regex("g1\\b|g1-").containsMatchIn(g)) return false
            val n = Regex("mali-?\\s*g(\\d+)").find(g)?.groupValues?.get(1)?.toIntOrNull() ?: return true
            return !(n / 100 in 6..9 || n == 77 || n == 78)
        }
        if ("powervr" in g) return true
        return false
    }
}
