package local.launcherfix;

import android.graphics.Bitmap;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.os.Build;
import android.view.View;

/** Match ImageView CENTER_CROP without resizing or copying wallpaper bitmaps, plus curated GLSL transition shaders. */
public final class WallpaperTransitionCrop {
    private WallpaperTransitionCrop() {}

    private static int lastRandomIdx = -1;
    private static final java.util.Random RNG = new java.util.Random();

    public static final String[] ALL_KEYS = {
        "random",
        "fade",
        "cinematic-drift",
        "glass-sweep",
        "soft-aperture",
        "aurora-silk"
    };

    public static synchronized String resolveEffect(String key) {
        if (key != null && !"random".equals(key)) {
            for (int i = 1; i < ALL_KEYS.length; i++) {
                if (ALL_KEYS[i].equals(key)) return key;
            }
        }
        int count = ALL_KEYS.length - 1;
        int pick = 1 + RNG.nextInt(count);
        if (pick == lastRandomIdx && count > 1) {
            pick = 1 + ((pick - 1 + 1 + RNG.nextInt(count - 1)) % count);
        }
        lastRandomIdx = pick;
        return ALL_KEYS[pick];
    }

    public static String label(String key, boolean vi) {
        if (key == null) return vi ? "Ngẫu nhiên" : "Random";
        switch (key) {
            case "fade":
                return vi ? "Mờ dần" : "Fade";
            case "cinematic-drift":
                return vi ? "Điện ảnh" : "Cinema";
            case "glass-sweep":
                return vi ? "Dải kính" : "Glass Sweep";
            case "soft-aperture":
                return vi ? "Mở từ tâm" : "Soft Aperture";
            case "aurora-silk":
                return vi ? "Lụa cực quang" : "Aurora silk";
            case "random":
            default:
                return vi ? "Ngẫu nhiên" : "Random";
        }
    }

    public static String customPrep(String key) {
        return null;
    }

    public static String customShader(String key) {
        if (key == null) return null;
        String motion = WallpaperMotion.body(key);
        if (motion != null) return motion;
        switch (key) {
            case "fade":
                return "void main(){float t=clamp(u_progress,0.0,1.0);float p=t*t*t*(t*(t*6.0-15.0)+10.0);gl_FragColor=mix(sampleOld(v_uv),sampleNew(v_uv),p);}\n";
            case "aurora-silk":
                // Optimized for 1080p TV GPUs: rational envelope curves, zero exp()/pow(), 2 texture fetches
                return "float motionProgress() { float t = clamp(u_progress, 0.0, 1.0); return t * t * t * (t * (t * 6.0 - 15.0) + 10.0); }\n"
                     + "void effectMain() {\n"
                     + "  float p = motionProgress();\n"
                     + "  float env = 4.0 * p * (1.0 - p);\n"
                     + "  float diag = v_uv.x * 0.75 + v_uv.y * 0.55;\n"
                     + "  float perp = v_uv.x * 0.55 - v_uv.y * 0.75;\n"
                     + "  float foldWave = sin(perp * 16.0 + p * 7.0);\n"
                     + "  float curtainEdge = p * 1.62 - 0.18 + 0.085 * foldWave;\n"
                     + "  float diff = diag - curtainEdge;\n"
                     + "  float reveal = 1.0 - smoothstep(-0.035, 0.035, diff);\n"
                     + "  float posDiff = max(diff, 0.0) * 4.5;\n"
                     + "  float pleatZone = (1.0 / (1.0 + posDiff * posDiff)) * env;\n"
                     + "  float zHeight = pleatZone * (0.5 + 0.5 * sin(diff * 36.0 - p * 12.0));\n"
                     + "  vec2 uvOld = clamp(vec2(v_uv.x - zHeight * 0.075, v_uv.y - zHeight * 0.050), 0.0, 1.0);\n"
                     + "  vec3 oldCol = sampleOld(uvOld).rgb;\n"
                     + "  float negDiff = max(-diff, 0.0) * 9.0;\n"
                     + "  float shadowZone = (1.0 / (1.0 + negDiff * negDiff)) * env;\n"
                     + "  vec2 uvNew = clamp(v_uv + vec2(shadowZone * 0.022, shadowZone * 0.016), 0.0, 1.0);\n"
                     + "  vec3 newCol = sampleNew(uvNew).rgb * (1.0 - shadowZone * 0.40);\n"
                     + "  vec3 irid = vec3(0.45, 0.88, 0.95) + vec3(0.35, -0.15, 0.25) * foldWave;\n"
                     + "  oldCol = oldCol * (0.78 + 0.32 * zHeight) + irid * (zHeight * zHeight) * 0.65;\n"
                     + "  float dh = diff * 32.0;\n"
                     + "  float hem = (1.0 / (1.0 + dh * dh)) * env;\n"
                     + "  vec3 mixed = mix(oldCol, newCol, reveal) + irid * hem * 0.75;\n"
                     + "  gl_FragColor = vec4(clamp(mixed, 0.0, 1.0), 1.0);\n"
                     + "}\n"
                     + "void main() {\n"
                     + "  if (u_progress <= 0.0) { gl_FragColor = sampleOld(v_uv); return; }\n"
                     + "  if (u_progress >= 1.0) { gl_FragColor = sampleNew(v_uv); return; }\n"
                     + "  effectMain();\n"
                     + "}\n";
            default:
                return null;
        }
    }

    static float[] bounds(int imageWidth, int imageHeight, int viewWidth, int viewHeight) {
        if (imageWidth <= 0 || imageHeight <= 0 || viewWidth <= 0 || viewHeight <= 0)
            return new float[]{0, 0, 1, 1};
        float scale = Math.max((float)viewWidth / imageWidth, (float)viewHeight / imageHeight);
        float width = imageWidth * scale, height = imageHeight * scale;
        // ImageView rounds the CENTER_CROP translation to device pixels.
        float left = -Math.round((viewWidth - width) * .5f) / width;
        float top = -Math.round((viewHeight - height) * .5f) / height;
        return new float[]{left, top, viewWidth / width, viewHeight / height};
    }

    /** Uploads a wallpaper Bitmap to GL_TEXTURE_2D, safely copying HARDWARE bitmaps to temporary software ARGB_8888. */
    public static void uploadTexture(int tex, Bitmap bitmap) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        if (bitmap == null || bitmap.isRecycled()) return;
        if (Build.VERSION.SDK_INT >= 26 && bitmap.getConfig() == Bitmap.Config.HARDWARE) {
            Bitmap sw = WallpaperLoads.toSoftwareCopy(bitmap);
            if (sw != null) {
                try {
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, sw, 0);
                } finally {
                    if (!sw.isRecycled()) sw.recycle();
                }
            }
            return;
        }
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0);
    }

    public static void bind(int program, Bitmap oldImage, Bitmap newImage, View host) {
        if (host == null) return;
        CrystalSoundEngine.playWallpaperApply(host.getContext());
        int width = host.getWidth(), height = host.getHeight();
        if (width <= 0 || height <= 0) {
            android.util.DisplayMetrics metrics = host.getResources().getDisplayMetrics();
            width = metrics.widthPixels; height = metrics.heightPixels;
        }
        int oldW = (oldImage != null && !oldImage.isRecycled()) ? oldImage.getWidth() : 0;
        int oldH = (oldImage != null && !oldImage.isRecycled()) ? oldImage.getHeight() : 0;
        int newW = (newImage != null && !newImage.isRecycled()) ? newImage.getWidth() : 0;
        int newH = (newImage != null && !newImage.isRecycled()) ? newImage.getHeight() : 0;
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "u_aspect"),
            (float)Math.max(1, width) / Math.max(1, height));
        GLES20.glUniform4fv(GLES20.glGetUniformLocation(program, "u_crop_old"), 1,
            bounds(oldW, oldH, width, height), 0);
        GLES20.glUniform4fv(GLES20.glGetUniformLocation(program, "u_crop_new"), 1,
            bounds(newW, newH, width, height), 0);
    }
}
