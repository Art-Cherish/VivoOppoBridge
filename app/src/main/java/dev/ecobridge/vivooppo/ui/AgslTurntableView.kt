package dev.ecobridge.vivooppo.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.util.AttributeSet
import android.view.View

/**
 * Real-time GPU 3D turntable renderer built on Android 13+ AGSL (RuntimeShader) using
 * signed-distance-field (SDF) raymarching, smooth-minimum organic blending, finite-difference
 * surface normals, 5-step SDF ambient occlusion, and studio softbox PBR lighting.
 *
 * All geometry, materials, and shaders are 100% original procedural code with zero bundled
 * vendor meshes, textures, or trademarks.
 */
class AgslTurntableView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    initialMode: Mode = Mode.EARBUDS,
) : View(context, attrs) {

    enum class Mode { EARBUDS, CASE }

    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var mode: Mode = initialMode
    private var runtimeShader: RuntimeShader? = null
    private var angleRad = 0f
    private var darkMode = false
    private var shaderFailed = false

    init {
        initShader()
    }

    fun setMode(newMode: Mode) {
        if (mode == newMode && runtimeShader != null) return
        mode = newMode
        shaderFailed = false
        initShader()
        invalidate()
    }

    private fun initShader() {
        val src = when (mode) {
            Mode.EARBUDS -> EARBUDS_AGSL
            Mode.CASE -> CASE_AGSL
        }
        runCatching {
            val shader = RuntimeShader(src)
            runtimeShader = shader
            shaderPaint.shader = shader
        }.onFailure {
            shaderFailed = true
            runtimeShader = null
            shaderPaint.shader = null
        }
    }

    fun setDarkMode(dark: Boolean) {
        if (darkMode == dark) return
        darkMode = dark
        invalidate()
    }

    fun setRotationAngle(radians: Float) {
        angleRad = radians
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || shaderFailed) return
        val shader = runtimeShader ?: return
        shader.setFloatUniform("uResolution", w, h)
        shader.setFloatUniform("uAngle", angleRad)
        shader.setFloatUniform("uDark", if (darkMode) 1.0f else 0.0f)
        canvas.drawRect(0f, 0f, w, h, shaderPaint)
    }

    companion object {
        private const val COMMON_MATH_AND_LIGHTING = """
uniform float2 uResolution;
uniform float uAngle;
uniform float uDark;

float2x2 rot2(float a) {
    float c = cos(a);
    float s = sin(a);
    return float2x2(c, -s, s, c);
}

float smin(float a, float b, float k) {
    float h = clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0);
    return mix(b, a, h) - k * h * (1.0 - h);
}

float smax(float a, float b, float k) {
    return -smin(-a, -b, k);
}

float sdCapsule(float3 p, float3 a, float3 b, float r) {
    float3 pa = p - a;
    float3 ba = b - a;
    float h = clamp(dot(pa, ba) / max(dot(ba, ba), 1e-6), 0.0, 1.0);
    return length(pa - ba * h) - r;
}

float sdRoundBox(float3 p, float3 b, float r) {
    float3 q = abs(p) - b;
    return length(max(q, 0.0)) + min(max(q.x, max(q.y, q.z)), 0.0) - r;
}

float sdEllipsoid(float3 p, float3 r) {
    float k0 = length(p / r);
    float k1 = length(p / (r * r));
    return k0 * (k0 - 1.0) / max(k1, 1e-5);
}

float hash31(float3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.yzx + 33.33);
    return fract((p.x + p.y) * p.z);
}

// Micro-pebble tactile ceramic grain for matte charging case shell.
float microGrain(float3 p) {
    float3 i = floor(p);
    float3 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float n000 = hash31(i + float3(0.0, 0.0, 0.0));
    float n100 = hash31(i + float3(1.0, 0.0, 0.0));
    float n010 = hash31(i + float3(0.0, 1.0, 0.0));
    float n110 = hash31(i + float3(1.0, 1.0, 0.0));
    float n001 = hash31(i + float3(0.0, 0.0, 1.0));
    float n101 = hash31(i + float3(1.0, 0.0, 1.0));
    float n011 = hash31(i + float3(0.0, 1.0, 1.0));
    float n111 = hash31(i + float3(1.0, 1.0, 1.0));
    float nx00 = mix(n000, n100, f.x);
    float nx10 = mix(n010, n110, f.x);
    float nx01 = mix(n001, n101, f.x);
    float nx11 = mix(n011, n111, f.x);
    return mix(mix(nx00, nx10, f.y), mix(nx01, nx11, f.y), f.z);
}

// 360-degree studio softbox tent environment so both front and rear turns look bright & tactile.
float3 studioEnv(float3 r, float roughness, float isDark) {
    float up = clamp(r.y * 0.5 + 0.5, 0.0, 1.0);
    float3 sky = mix(float3(0.79, 0.78, 0.75), float3(0.99, 0.99, 0.97), smoothstep(0.10, 0.90, up));
    if (isDark > 0.5) {
        sky = mix(float3(0.32, 0.34, 0.38), float3(0.90, 0.92, 0.95), smoothstep(0.10, 0.95, up));
    }
    float sharp = mix(28.0, 3.5, roughness);
    // Warm overhead-left key softbox strip.
    float3 l1 = normalize(float3(-0.55, 0.72, 0.42));
    float box1 = pow(max(dot(r, l1), 0.0), sharp) * mix(1.35, 0.48, roughness);
    // Cool crisp right side rim strip.
    float3 l2 = normalize(float3(0.84, 0.28, -0.30));
    float box2 = pow(max(dot(r, l2), 0.0), sharp * 0.75) * mix(0.95, 0.32, roughness);
    // Balanced rear bounce softbox so 180-degree turntable view stays creamy ivory.
    float3 l3 = normalize(float3(-0.30, 0.42, -0.85));
    float box3 = pow(max(dot(r, l3), 0.0), mix(10.0, 2.5, roughness)) * mix(0.68, 0.28, roughness);
    // Frontal fill softbox.
    float3 l4 = normalize(float3(0.22, 0.25, 0.94));
    float box4 = pow(max(dot(r, l4), 0.0), mix(12.0, 2.8, roughness)) * mix(0.60, 0.24, roughness);

    // Subtle crisp vertical studio dark-flag strip for realistic metallic titanium contrast.
    float vFlag = 1.0 - smoothstep(0.0, 0.14 + roughness * 0.18, abs(r.x - 0.18));
    sky *= mix(1.0, 0.56, vFlag * (1.0 - roughness * 0.60));
    return sky +
        float3(1.00, 0.98, 0.94) * box1 +
        float3(0.92, 0.95, 1.00) * box2 +
        float3(0.99, 0.98, 0.95) * box3 +
        float3(0.99, 0.98, 0.96) * box4;
}

float3 shadePbr(
    float3 p,
    float3 n,
    float3 v,
    float3 albedo,
    float metallic,
    float roughness,
    float ao,
    float isDark
) {
    // Camera-balanced soft studio lighting keeps front, side, and back turns equally refined.
    float3 keyDir = normalize(float3(-0.46, 0.70, 0.54));
    float3 fillDir = normalize(float3(0.68, 0.28, -0.68));
    float3 rimDir = normalize(float3(0.25, 0.62, -0.74));

    float ndv = max(dot(n, v), 0.001);
    float ndlKey = max(dot(n, keyDir), 0.0);
    float ndlRim = max(dot(n, rimDir), 0.0);

    // Wide wrap diffuse mimics a glowing 360-degree photography lightbox.
    float wrapKey = clamp((dot(n, keyDir) + 0.68) / 1.68, 0.0, 1.0);
    float wrapFill = clamp((dot(n, fillDir) + 0.75) / 1.75, 0.0, 1.0);
    float hemi = 0.50 + 0.50 * n.y;

    float3 f0 = mix(float3(0.04), albedo, metallic);
    float3 fresnel = f0 + (max(float3(1.0 - roughness), f0) - f0) * pow(max(1.0 - ndv, 0.0), 5.0);

    float3 kd = (1.0 - fresnel) * (1.0 - metallic);
    float3 diffuse = kd * albedo * (
        float3(1.00, 0.98, 0.95) * wrapKey * 0.56 +
        float3(0.93, 0.95, 0.99) * wrapFill * 0.42 +
        float3(0.97, 0.96, 0.94) * mix(0.24, 0.42, hemi)
    );

    // GGX specular lobe for crisp ceramic & satin-metal highlights.
    float3 hKey = normalize(keyDir + v);
    float ndh = max(dot(n, hKey), 0.0);
    float a = max(roughness * roughness, 0.010);
    float a2 = a * a;
    float denom = ndh * ndh * (a2 - 1.0) + 1.0;
    float D = a2 / max(3.14159 * denom * denom, 0.0001);
    float3 specKey = D * fresnel * ndlKey * 0.52 * float3(1.0, 0.98, 0.95);

    // Soft opposite rim highlight keeps edge contours crisp over white sheets.
    float3 hRim = normalize(rimDir + v);
    float specRim = pow(max(dot(n, hRim), 0.0), mix(34.0, 6.0, roughness)) * ndlRim * 0.30;

    float3 r = reflect(-v, n);
    float3 env = studioEnv(r, roughness, isDark);
    float envStrength = mix(0.28, 0.96, metallic) * (1.0 - roughness * 0.30);

    float3 col = diffuse * ao + specKey * ao + env * fresnel * envStrength * ao + float3(0.99, 0.99, 1.0) * specRim;

    // Gentle edge occlusion anchors light ceramic edges cleanly against a white card.
    float rimContrast = pow(max(1.0 - ndv, 0.0), 3.2);
    col *= mix(1.0, mix(0.86, 1.06, isDark), rimContrast * (1.0 - metallic * 0.45));
    return col;
}
"""

        /**
         * Procedural 3D pebble charging case: pure smooth wide-oval ellipsoid silhouette,
         * fine equatorial lid seam, sleek recessed rear hinge plate, pinpoint LED dot,
         * and warm satin-ceramic micro-grain finish.
         */
        private const val CASE_AGSL = """
$COMMON_MATH_AND_LIGHTING

float mapCaseShell(float3 p) {
    // Pure smooth wide horizontal pebble oval — zero boxy corner bulges.
    float d = sdEllipsoid(p, float3(0.68, 0.555, 0.285));
    // Crisp equatorial parting seam slightly above the equator.
    float seamPlane = abs(p.y - 0.13);
    float seamBand = smoothstep(0.015, 0.0, seamPlane);
    d += seamBand * 0.012;
    return d;
}

float mapHinge(float3 p) {
    // Sleek flush anodized metallic hinge bar straddling the rear equatorial seam.
    float3 hp = p - float3(0.0, 0.13, -0.268);
    return sdRoundBox(hp, float3(0.185, 0.036, 0.018), 0.014);
}

float mapCase(float3 p) {
    float shell = mapCaseShell(p);
    float hingeSlot = mapHinge(p - float3(0.0, 0.0, 0.009)) - 0.004;
    shell = smax(shell, -hingeSlot, 0.007);
    float hinge = mapHinge(p);
    return min(shell, hinge);
}

float3 calcNormalCase(float3 p) {
    float e = 0.0020;
    float3 n = normalize(float3(
        mapCase(p + float3(e, 0.0, 0.0)) - mapCase(p - float3(e, 0.0, 0.0)),
        mapCase(p + float3(0.0, e, 0.0)) - mapCase(p - float3(0.0, e, 0.0)),
        mapCase(p + float3(0.0, 0.0, e)) - mapCase(p - float3(0.0, 0.0, e))
    ) + 1e-6);
    float dHinge = mapHinge(p);
    if (dHinge > 0.01) {
        float g0 = microGrain(p * 48.0);
        float gx = microGrain((p + float3(0.014, 0.0, 0.0)) * 48.0) - g0;
        float gy = microGrain((p + float3(0.0, 0.014, 0.0)) * 48.0) - g0;
        n = normalize(n + float3(gx, gy, 0.0) * 0.022);
    }
    return n;
}

float calcAoCase(float3 p, float3 n) {
    float occ = 0.0;
    float sca = 1.0;
    for (int i = 1; i <= 5; i++) {
        float h = 0.02 + 0.052 * float(i);
        float d = mapCase(p + h * n);
        occ += (h - d) * sca;
        sca *= 0.72;
    }
    return clamp(1.0 - 2.1 * occ, 0.42, 1.0);
}

half4 main(float2 fragCoord) {
    float2 uv = (fragCoord - 0.5 * uResolution) / max(min(uResolution.x, uResolution.y), 1.0);
    uv.y = -uv.y;

    float3 ro = float3(0.0, 0.09, 2.55);
    float3 rd = normalize(float3(uv * 0.62, -1.0));

    float2x2 pitch = rot2(-0.06);
    float2x2 yaw = rot2(-uAngle);

    float3 roT = ro;
    roT.yz = pitch * roT.yz;
    roT.xz = yaw * roT.xz;

    float3 rdT = rd;
    rdT.yz = pitch * rdT.yz;
    rdT.xz = yaw * rdT.xz;

    // Soft grounded shadow hugging beneath the pebble silhouette.
    float shadowDist = length(float2(uv.x / (0.40 + 0.09 * abs(cos(uAngle))), (uv.y + 0.39) / 0.062));
    float shadow = exp(-shadowDist * shadowDist * 2.0) * mix(0.11, 0.36, uDark);

    // Bounding-sphere early-out skips empty background pixels in 1 ALU check.
    float bProj = dot(-roT, rdT);
    float3 closest = roT + rdT * max(bProj, 0.0);
    if (dot(closest, closest) > 0.85 * 0.85) {
        return half4(0.0, 0.0, 0.0, half(shadow));
    }

    float t = 0.2;
    float hit = 0.0;
    for (int i = 0; i < 52; i++) {
        float3 p = roT + rdT * t;
        float d = mapCase(p);
        if (d < 0.0012) {
            hit = 1.0;
            break;
        }
        if (t > 4.5) break;
        t += d * 0.92;
    }

    if (hit < 0.5) {
        return half4(0.0, 0.0, 0.0, half(shadow));
    }

    float3 p = roT + rdT * t;
    float3 n = calcNormalCase(p);
    float ao = calcAoCase(p, n);

    float dHinge = mapHinge(p);
    float isHinge = 1.0 - smoothstep(0.001, 0.007, dHinge);
    float seamDark = smoothstep(0.018, 0.002, abs(p.y - 0.13));

    // Warm ivory satin ceramic body; sleek brushed silver anodized hinge on back.
    float3 bodyAlbedo = mix(float3(0.955, 0.946, 0.922), float3(0.84, 0.83, 0.80), seamDark * 0.65);
    float3 hingeAlbedo = float3(0.82, 0.80, 0.77);
    float3 albedo = mix(bodyAlbedo, hingeAlbedo, isHinge);
    float metallic = mix(0.02, 0.78, isHinge);
    float roughness = mix(0.40, 0.24, isHinge);

    ao *= mix(1.0, 0.64, seamDark * (1.0 - isHinge));

    if (isHinge > 0.5) {
        float brush = microGrain(float3(p.x * 7.0, p.y * 105.0, p.z * 7.0));
        albedo *= mix(0.96, 1.03, brush);
    }

    float3 col = shadePbr(p, n, -rdT, albedo, metallic, roughness, ao, uDark);

    // Subtle pinpoint emerald status indicator dot on front face.
    if (p.z > 0.22) {
        float ledDist = length(p.xy - float2(0.0, 0.005));
        float ledCore = smoothstep(0.014, 0.006, ledDist);
        float ledHalo = smoothstep(0.036, 0.0, ledDist) * 0.22;
        col = mix(col, float3(0.08, 0.74, 0.50), clamp(ledCore + ledHalo, 0.0, 0.92));
    }

    col = col / (col + float3(0.26)) * 1.24;
    col = clamp(col, 0.0, 1.0);
    return half4(half3(col), 1.0);
}
"""

        /**
         * Procedural 3D stemmed in-ear earbud pair orbiting around a shared vertical axis:
         * smooth cylindrical brushed titanium stems (zero flat slicing edges), clean full-wrap
         * bottom chrome charging rings, organically blended pearl-ceramic housings, angled soft
         * silicone ear-tips, and subtle refined inner acoustic details.
         */
        private const val EARBUDS_AGSL = """
$COMMON_MATH_AND_LIGHTING

// Returns float2(distance, materialId):
// 0..1 = pearl ceramic to brushed titanium blend, 1.35 = chrome charging collar,
// 2.0 = subtle acoustic vent/sensor, 3.0 = soft matte silicone tip.
float2 mapSingleEarbud(float3 p, float side) {
    // Work in canonical left-ear space (stem outer left, ear-tip points right toward center).
    float3 q = float3(p.x * (-side), p.y, p.z);
    q.x += 0.42;

    // 1. Sleek smooth rounded-cylindrical metallic stem (no flat box slicing!).
    float stem = sdCapsule(q, float3(0.0, -0.32, 0.0), float3(0.0, 0.19, 0.0), 0.056);
    float elbow = sdCapsule(q, float3(0.0, 0.18, 0.0), float3(0.080, 0.275, 0.020), 0.068);
    float dMetal = smin(stem, elbow, 0.052);

    // 2. Smoothly blended pearl-ceramic acoustic chamber.
    float3 headCenter = float3(0.145, 0.240, 0.048);
    float3 hp = q - headCenter;
    hp.xy = rot2(0.30) * hp.xy;
    float dHead = sdEllipsoid(hp, float3(0.148, 0.128, 0.114));
    float dBody = smin(dMetal, dHead, 0.058);

    // Smooth brushed-titanium -> pearl-ceramic material split across the neck curve.
    float matBody = 1.0 - smoothstep(-0.015, 0.048, q.x - 0.062);

    // Full cylindrical chrome charging collar around the very bottom tip of the stem.
    if (q.y < -0.318 && matBody > 0.5) {
        matBody = 1.35;
    }

    // 3. Soft matte silicone ear-tip extending smoothly inward and slightly downward.
    float3 tp = q - float3(0.282, 0.192, 0.088);
    tp.xy = rot2(0.34) * tp.xy;
    tp.xz = rot2(-0.20) * tp.xz;
    float dTipOuter = sdEllipsoid(tp, float3(0.092, 0.092, 0.088));
    float dNozzleCut = length(tp - float3(0.080, 0.0, 0.0)) - 0.048;
    float dTip = smax(dTipOuter, -dNozzleCut, 0.014);

    float d = min(dBody, dTip);
    float mat = matBody;
    if (dTip < dBody) {
        mat = 3.0;
    }

    // 4. Subtle refined wear sensor & micro acoustic vent (kept small & dark-slate, never oversized).
    float3 sp = q - float3(0.155, 0.185, -0.056);
    float dSensor = sdEllipsoid(sp, float3(0.028, 0.017, 0.015));
    if (dSensor < d + 0.002) {
        mat = 2.0;
    }

    float3 gp = q - float3(0.122, 0.282, -0.060);
    float dGrille = length(gp) - 0.015;
    if (dGrille < d + 0.002) {
        mat = 2.0;
    }

    return float2(d, mat);
}

float2 mapEarbuds(float3 p) {
    float2 left = mapSingleEarbud(p, -1.0);
    float2 right = mapSingleEarbud(p, 1.0);
    return (left.x < right.x) ? left : right;
}

float3 calcNormalEarbuds(float3 p) {
    float e = 0.0018;
    return normalize(float3(
        mapEarbuds(p + float3(e, 0.0, 0.0)).x - mapEarbuds(p - float3(e, 0.0, 0.0)).x,
        mapEarbuds(p + float3(0.0, e, 0.0)).x - mapEarbuds(p - float3(0.0, e, 0.0)).x,
        mapEarbuds(p + float3(0.0, 0.0, e)).x - mapEarbuds(p - float3(0.0, 0.0, e)).x
    ) + 1e-6);
}

float calcAoEarbuds(float3 p, float3 n) {
    float occ = 0.0;
    float sca = 1.0;
    for (int i = 1; i <= 5; i++) {
        float h = 0.018 + 0.045 * float(i);
        float d = mapEarbuds(p + h * n).x;
        occ += (h - d) * sca;
        sca *= 0.72;
    }
    return clamp(1.0 - 2.2 * occ, 0.40, 1.0);
}

half4 main(float2 fragCoord) {
    float2 uv = (fragCoord - 0.5 * uResolution) / max(min(uResolution.x, uResolution.y), 1.0);
    uv.y = -uv.y;

    float3 ro = float3(0.0, 0.04, 2.38);
    float3 rd = normalize(float3(uv * 0.55, -1.0));

    float2x2 pitch = rot2(-0.06);
    float2x2 yaw = rot2(-uAngle);

    float3 roT = ro;
    roT.yz = pitch * roT.yz;
    roT.xz = yaw * roT.xz;

    float3 rdT = rd;
    rdT.yz = pitch * rdT.yz;
    rdT.xz = yaw * rdT.xz;

    // Two subtle soft shadows orbiting directly beneath both cylindrical stems.
    float sx = 0.32 * cos(uAngle);
    float dSh1 = length(float2((uv.x + sx) / 0.125, (uv.y + 0.34) / 0.042));
    float dSh2 = length(float2((uv.x - sx) / 0.125, (uv.y + 0.34) / 0.042));
    float sh1 = exp(-dSh1 * dSh1 * 2.0);
    float sh2 = exp(-dSh2 * dSh2 * 2.0);
    float shadow = clamp((sh1 + sh2) * mix(0.09, 0.30, uDark), 0.0, 0.34);

    float bProj = dot(-roT, rdT);
    float3 closest = roT + rdT * max(bProj, 0.0);
    if (dot(closest, closest) > 0.88 * 0.88) {
        return half4(0.0, 0.0, 0.0, half(shadow));
    }

    float t = 0.25;
    float hit = 0.0;
    float mat = 0.0;
    for (int i = 0; i < 56; i++) {
        float3 p = roT + rdT * t;
        float2 res = mapEarbuds(p);
        if (res.x < 0.0012) {
            hit = 1.0;
            mat = res.y;
            break;
        }
        if (t > 4.3) break;
        t += res.x * 0.90;
    }

    if (hit < 0.5) {
        return half4(0.0, 0.0, 0.0, half(shadow));
    }

    float3 p = roT + rdT * t;
    float3 n = calcNormalEarbuds(p);
    float ao = calcAoEarbuds(p, n);

    float3 albedo;
    float metallic;
    float roughness;

    if (mat > 2.5) {
        // Silky translucent-matte ivory silicone ear-tip.
        albedo = float3(0.955, 0.950, 0.935);
        metallic = 0.0;
        roughness = 0.42;
    } else if (mat > 1.7) {
        // Subtle dark-slate acoustic vent / IR wear sensor.
        albedo = float3(0.22, 0.24, 0.28);
        metallic = 0.14;
        roughness = 0.28;
    } else if (mat > 1.2) {
        // Polished dark-chrome charging contact collar on stem bottom.
        albedo = float3(0.36, 0.35, 0.34);
        metallic = 0.96;
        roughness = 0.16;
    } else {
        // Rich liquid-metal champagne-silver stems blended into creamy pearl-ceramic heads.
        float3 pearl = float3(0.958, 0.952, 0.935);
        float3 titanium = float3(0.76, 0.74, 0.70);
        albedo = mix(pearl, titanium, clamp(mat, 0.0, 1.0));
        metallic = mix(0.05, 0.94, clamp(mat, 0.0, 1.0));
        roughness = mix(0.22, 0.20, clamp(mat, 0.0, 1.0));
    }

    float3 col = shadePbr(p, n, -rdT, albedo, metallic, roughness, ao, uDark);
    col = col / (col + float3(0.26)) * 1.24;
    col = clamp(col, 0.0, 1.0);
    return half4(half3(col), 1.0);
}
"""
    }
}
