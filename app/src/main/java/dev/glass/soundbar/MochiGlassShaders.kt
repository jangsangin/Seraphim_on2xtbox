// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0
//
// Personal build only. Ported from mochi-compose effect/glass/engine (LiquidShaders.kt), whose notices
// say the optics come from https://liquid.refract.im/launch/, published there with the author's
// permission and without an open-source license. Do not publish this file or an APK built with it.

package dev.glass.soundbar

/** Smooths one half-size backdrop level. */
internal const val MochiDownShader = """
uniform shader content;
uniform float2 uValid;
float4 s(float2 c, float2 off) { return float4(content.eval(clamp(c + off, float2(0.5), uValid))); }
half4 main(float2 c) {
    float4 r = s(c, float2(0.0)) * 0.10546875
        + (s(c, float2(-1.0, 0.0)) + s(c, float2(1.0, 0.0)) + s(c, float2(0.0, -1.0)) + s(c, float2(0.0, 1.0))) * 0.0902099609375
        + (s(c, float2(-1.0, -1.0)) + s(c, float2(-1.0, 1.0)) + s(c, float2(1.0, -1.0)) + s(c, float2(1.0, 1.0))) * 0.07708740234375
        + (s(c, float2(-2.0, 0.0)) + s(c, float2(2.0, 0.0)) + s(c, float2(0.0, -2.0)) + s(c, float2(0.0, 2.0))) * 0.05633544921875;
    r.rgb *= step(float3(1e-4), abs(r.rgb));
    return half4(r);
}
"""

/** Shape distance and face colour matrix. */
private const val MochiGeometry = """
uniform float uCount;
uniform float4 uEl[12];
uniform float4 uElR[12];
uniform float4 uFace0;
uniform float4 uFace1;
uniform float4 uFace2;
uniform float uLumaComp;

float3 supercircle(float2 p, float2 b, float r, float2 k) {
    r = abs(r);
    float R = r * 1.5286649465560913;
    float rr = mix(R, r, max(k.x, k.y));
    float2 q = p - b + rr;
    float2 u = abs(max(float2(0.0), (p - b + R) / R));
    float L = length(u);
    float umax = max(u.x, u.y);
    float umin = min(u.x, u.y);
    float t = umax == 0.0 ? 0.0 : clamp(umin / umax, 0.0, 1.0);
    float poly = (((-0.9260540008544922 * t + 3.1560099124908447) * t - 3.6412200927734375) * t + 1.268030047416687) * t + 0.2685309946537018;
    float s1 = L + 1.0 - 1.0 / (1.0 - t * t * clamp(L, 0.0, 1.0) * poly);
    float2 wv = max(float2(0.0), u * 1.5286649465560913 - 0.5286650061607361);
    float s2 = length(wv) * 0.6541655659675598 + 0.3458344340324402;
    float sg = (u.y > u.x) ? 1.0 : -1.0;
    float sel = clamp(0.5 - sg + sg * t, 0.0, 1.0);
    float f = mix(mix(s1, s2, k.x), mix(s1, s2, k.y), sel) - 1.0;
    float2 m = max(float2(0.0), q);
    float mm = dot(m, m);
    float2 n = (mm > 0.0 && m.x + m.y > 0.0) ? m * inversesqrt(mm) : (q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0));
    return float3(min(max(q.x, q.y), 0.0) + R * f, n);
}
float smin(float a, float b, float k) {
    if (k <= 0.0) return min(a, b);
    float h = max(k - abs(a - b), 0.0) / k;
    return min(a, b) - h * h * k * 0.25;
}
float groupD(float2 P) {
    float d = 1e5;
    for (int i = 0; i < 12; i++) {
        if (float(i) >= uCount) break;
        float e = supercircle(abs(P - uEl[i].xy), uEl[i].zw, uElR[i].x, uElR[i].yz).x;
        d = i == 0 ? e : smin(d, e, uElR[i].w);
    }
    return d;
}
float sdfAt(float2 P) { return groupD(P); }
float3 faceMatrix(float3 c) {
    float3 x = c;
    if (uLumaComp > 0.0) {
        float L = dot(float3(0.212646484375, 0.71533203125, 0.07220458984375), c);
        float k = clamp(1.0 - L * uLumaComp, 0.0, 1.0);
        x = mix(float3(k * L), k * c, (1.0 - k) * 0.300048828125 + 1.0);
    }
    return float3(dot(x, uFace0.xyz), dot(x, uFace1.xyz), dot(x, uFace2.xyz)) + float3(uFace0.w, uFace1.w, uFace2.w);
}
float2 shapeAt(float2 P, out float d, float maxGradDist) {
    if (uCount < 1.5) {
        float2 p = P - uEl[0].xy;
        float3 sc = supercircle(abs(p), uEl[0].zw, uElR[0].x, uElR[0].yz);
        d = sc.x;
        return normalize(sc.yz * float2(p.x >= 0.0 ? 1.0 : -1.0, p.y >= 0.0 ? 1.0 : -1.0));
    }
    d = groupD(P);
    if (d > maxGradDist) return float2(1.0, 0.0);
    float2 g = float2(
        groupD(P + float2(0.25, 0.0)) - groupD(P - float2(0.25, 0.0)),
        groupD(P + float2(0.0, 0.25)) - groupD(P - float2(0.0, 0.25))
    );
    float g2 = dot(g, g);
    float2 n = g2 > 0.0 ? g * inversesqrt(g2) : float2(1.0, 0.0);
    d /= clamp(sqrt(g2) * 2.0, 0.35, 1.0);
    return n;
}
"""

/** Reads the backdrop levels: level 0 on top, the smaller ones in a row below it. */
private const val MochiCommon = MochiGeometry + """
uniform shader content;
uniform float2 uLane0;
uniform float2 uValid;
uniform float2 uBackSize;
uniform float2 uBackOrigin;
uniform float uBackScale;
uniform float uMaxLod;
uniform float4 uCap;
uniform float uCapOn;
uniform float4 uUnderTint;

float3 toStraight(float4 v) {
    float3 r = v.rgb * step(float3(1e-4), abs(v.rgb));
    return r / max(v.a, 1e-4);
}
float3 applyUnderTint(float3 c) {
    return uUnderTint.a > 0.0 ? mix(c, uUnderTint.rgb, uUnderTint.a) : c;
}
float lodFor(float r) { return max(0.0, log2(r < 2.0 ? r * 0.5 + 1.0 : r)); }
float4 levelS(float2 t0, float L, float s) {
    float2 sz = uBackSize * s;
    float2 ct = min(t0, uValid);
    // Smaller levels must not mix in what lies past the last valid pixel.
    float2 p = clamp(ct * s, float2(0.5), max(min(sz, (uValid + 0.5) * s) - 0.5, float2(0.5)));
    float2 base = L < 0.5
        ? uLane0
        : float2(uLane0.x + uBackSize.x * (1.0 - 2.0 * s) + 2.0 * (L - 1.0), uLane0.y + uBackSize.y + 2.0);
    return float4(content.eval(base + p));
}
float4 level(float2 t0, float L) {
    return levelS(t0, L, exp2(-L));
}
float4 sampleB(float2 t0, float lod) {
    if (uCapOn > 0.0) {
        float ht = exp2(lod);
        t0 = clamp(t0, uCap.xy + ht, max(uCap.xy + ht, uCap.zw - ht));
    }
    lod = clamp(lod, 0.0, uMaxLod);
    float l = floor(lod);
    float f = lod - l;
    float s = exp2(-l);
    float4 a = levelS(t0, l, s);
    if (f < 0.001) return a;
    return mix(a, levelS(t0, l + 1.0, s * 0.5), f);
}
// For averages and coverage, where a single rough value is enough.
float4 roughB(float2 t0, float lod) {
    return sampleB(t0, lod);
}
float bevel(float amt, float invH, float d) {
    float t = clamp(invH * -d, 0.0, 1.0);
    return amt - clamp(sqrt((2.0 - t) * t), 0.0, 1.0) * amt;
}
float ramp(float x, float a, float b) { return b == a ? step(a, x) : clamp((x - a) / (b - a), 0.0, 1.0); }
"""

/** Tint, press light and edge highlights. */
private const val MochiFinishOptics = """
float4 applyLiquidTint(float4 res, float3 dst, float tA, float4 tm0, float4 tm1, float4 tm2) {
    float3 v = clamp(
        float3(dot(dst, tm0.xyz), dot(dst, tm1.xyz), dot(dst, tm2.xyz)) + float3(tm0.w, tm1.w, tm2.w),
        0.0,
        1.0
    );
    return float4(tA * v + (1.0 - tA) * res.rgb, tA + (1.0 - tA) * res.a);
}

float4 applyLiquidPress(float4 res, float3 dst, float ci, float2 P, float4 pr, float prS) {
    float3 v = clamp(
        float3(
            dot(dst, float3(1.1575, -0.1431, -0.0144)),
            dot(dst, float3(-0.0425, 1.057, -0.0145)),
            dot(dst, float3(-0.0426, -0.143, 1.1856))
        ) + 0.05,
        0.0,
        1.0
    );
    float ab = pr.x * ci;
    res = float4(ab * v + (1.0 - ab) * res.rgb, ab + (1.0 - ab) * res.a);
    float2 dg = (P - pr.zw) / prS;
    float ag = pr.y * 0.33 * exp(-0.5 * dot(dg, dg)) * ci;
    return float4(float3(ag) + (1.0 - ag) * res.rgb, ag + (1.0 - ag) * res.a);
}

float4 applyLiquidHighlight2(float4 res, float3 dst, float H, float4 hlm0, float4 hlm1, float4 hlm2) {
    float3 v = clamp(
        1.0864 * (float3(dot(dst, hlm0.xyz), dot(dst, hlm1.xyz), dot(dst, hlm2.xyz)) + float3(hlm0.w, hlm1.w, hlm2.w)),
        -0.75,
        1.0859375
    );
    return H <= 1.0
        ? float4(H * v + (1.0 - H) * res.rgb, H + (1.0 - H) * res.a)
        : float4(clamp(mix(dst, v, H), 0.0, 1.0), 1.0);
}

float4 finalizeLiquidOutput(float4 res) {
    return clamp(res, 0.0, 1.0);
}

float3 frostedFace(float3 s) {
    float3 c = clamp(s, 0.0, 1.0);
    float isDark = clamp((0.45 - uFace0.w) * 3.0, 0.0, 1.0);
    if (isDark > 0.001) {
        c = c / (1.0 + 0.32 * isDark * c);
    } else {
        float luma = dot(c, float3(0.2126, 0.7152, 0.0722));
        float shadowLift = (1.0 - smoothstep(0.0, 0.35, luma)) * 0.06;
        c = c + shadowLift * (1.0 - min(c, float3(1.0)));
    }
    float3 fm = min(faceMatrix(c), float3(1.0));
    float3 lo = max(0.06 - fm, float3(0.0));
    fm = max(fm, float3(0.06)) - 0.06 * (lo / (0.06 + lo));
    return fm;
}

float4 applyFrostedHairline(float4 res, float cov, float d, float2 n, float fw, float densityVal) {
    if (cov <= 1e-4) return res;
    float strokePt = max(0.65, 1.0 / max(densityVal, 0.5));
    float X = -d;
    float aaInner = clamp((strokePt - X) / fw + 0.5, 0.0, 1.0);
    if (aaInner <= 1e-4) return res;
    float topFactor = clamp(0.5 - 0.5 * n.y, 0.0, 1.0);
    float darkFactor = clamp((0.72 - uFace0.w) / 0.58, 0.0, 1.0);
    float lightRim = mix(0.22, 0.52, topFactor);
    float darkRim = mix(0.07, 0.16, topFactor);
    float rimAlpha = aaInner * mix(lightRim, darkRim, darkFactor);
    float rimPeak = 1.0;
    res.rgb = mix(res.rgb, float3(rimPeak * res.a), rimAlpha);
    return res;
}
"""

/** Refraction, blur, edge bleed and highlights in one pass. ColorGlass change: keeps the backdrop alpha. */
internal const val MochiGlassShader = MochiCommon + MochiFinishOptics + """
uniform float uInnerAmt;
uniform float uInnerInvH;
uniform float uOuterAmt;
uniform float uOuterInvH;
uniform float uRefrOpacity;
uniform float uBlurRadius;
uniform float4 uBlurAlpha;
uniform float4 uBlurDist;
uniform float uBleedAmt;
uniform float uBleedInvH;
uniform float4 uBleedLod;
uniform float uBleedOpacity;
uniform float2 uBleedDarken;
uniform float4 uBleed0;
uniform float4 uBleed1;
uniform float4 uBleed2;
uniform float4 uBF;
uniform float4 uBFLod;
uniform float uBFEnabled;

uniform float uDensity;
uniform float2 uFinishOrigin;
uniform float uFinishW;
uniform float uFinishH;
uniform float uShInvR;
uniform float uShOpacity;
uniform float uRingOpacity;
uniform float uKFSpread;
uniform float uKFAmount;
uniform float uKFBias;
uniform float uFaceMatOn;
uniform float uClampLimit;
uniform float uHL;
uniform float4 uHLM0;
uniform float4 uHLM1;
uniform float4 uHLM2;
uniform float uHLOval;
uniform float uTintA;
uniform float4 uMilk;
uniform float uTintGrow;
uniform float uTintOn[12];
uniform float4 uTM0;
uniform float4 uTM1;
uniform float4 uTM2;
uniform float4 uPr;
uniform float uPrS;
uniform float uPrIdx;
uniform float4 uPrEl;
uniform float4 uPrElR;
uniform float uFade;
uniform float uBoost;
// Edge band: width and bend in dp, then gain and lift at its outer end.
uniform float4 uBand;
// Edge light: brightness and width factors, then how far red and blue split.
uniform float3 uRim;
uniform float2 uLight;
// 0 is off, 1 protects light labels, 2 protects dark ones.
uniform float uAdapt;
// How strongly the whole body magnifies, fading to nothing at the edge.
uniform float uBody;
// Darkness of a tinted-window film, 0 to 1.
uniform float uFilm;
uniform float uBandLod;
// The least blur anywhere. mochi leaves the middle of small shapes sharp.
uniform float uLeastBlur;

// Darkens like film on a window: colours stay, shadows deepen, and nothing turns grey.
float3 filmed(float3 c, float k) {
    float l = clamp(dot(c, float3(0.2126, 0.7152, 0.0722)), 0.0, 1.0);
    return c * (1.0 - k) * mix(1.0, 0.7 + 0.3 * l, k);
}

float blurAt(float x) {
    return uBlurAlpha.x - (uBlurAlpha.y * ramp(x, uBlurDist.x, uBlurDist.y) + uBlurAlpha.z * ramp(x, uBlurDist.y, uBlurDist.z) + uBlurAlpha.w * ramp(x, uBlurDist.z, uBlurDist.w));
}
float4 samplePrecomp(float2 t0, float4 lodInfo, float rawLod) {
    if (uCapOn > 0.0) {
        float ht = exp2(rawLod);
        t0 = clamp(t0, uCap.xy + ht, max(uCap.xy + ht, uCap.zw - ht));
    }
    float4 a = levelS(t0, lodInfo.x, lodInfo.z);
    if (lodInfo.y < 0.001) return a;
    return mix(a, levelS(t0, lodInfo.x + 1.0, lodInfo.w), lodInfo.y);
}
float erfp(float x) {
    float s = clamp(x * 0.25 + 0.5, 0.0, 1.0) * 4.0 - 2.0;
    float s2 = s * s;
    return (((0.0029544830322265625 * s2 - 0.034454345703125) * s2 + 0.168212890625) * s2 - 0.560546875) * s + 0.5;
}
float tintGrad(float x) {
    float t = clamp(x * 0.1, 0.0, 1.0);
    float num = (((-0.3899049 * t - 1.4769287) * t + 4.4646204) * t - 3.5882349) * t + 1.0;
    float den = (((3.7781107 * t - 8.4076027) * t + 8.8032015) * t - 4.5733695) * t + 1.0;
    return clamp((1.0 - t) * num / den, 0.0, 1.0);
}
float3 page(float2 uv) {
    float2 p = clamp(uv, float2(0.5), uValid);
    return applyUnderTint(toStraight(float4(content.eval(uLane0 + p))));
}

half4 main(float2 coord) {
    if (coord.x >= uFinishW || coord.y >= uFinishH) return half4(0.0);
    float2 P = coord / uDensity + uFinishOrigin;
    float d;
    float2 n = shapeAt(P, d, 1.5 + 2.0 / max(uDensity, 0.25));
    float fw = max((abs(n.x) + abs(n.y)) / uDensity, 1e-4);
    float cov = clamp(0.5 - d / fw, 0.0, 1.0);
    float2 uv = (P - uBackOrigin) * uBackScale;
    if (uBody > 0.0) {
        float2 fromMid = P - uEl[0].xy;
        float2 q = fromMid / max(uEl[0].zw, float2(1e-3));
        q *= q;
        float w = clamp(1.0 - length(q), 0.0, 1.0);
        uv -= fromMid * (uBody * w * w * (3.0 - 2.0 * w) * uBackScale);
    }
    // Gain, lift and film from the average brightness behind the whole surface.
    float3 adapt = float3(1.0, 0.0, uFilm);
    if (uAdapt > 0.5) {
        float2 mid = (uEl[0].xy - uBackOrigin) * uBackScale;
        float2 off = uEl[0].zw * 0.5 * uBackScale;
        float lod = clamp(floor(log2(max(min(off.x, off.y), 1.0))), 0.0, uMaxLod);
        float3 sum = toStraight(roughB(mid, lod))
            + toStraight(roughB(mid + off, lod)) + toStraight(roughB(mid - off, lod))
            + toStraight(roughB(mid + float2(off.x, -off.y), lod)) + toStraight(roughB(mid + float2(-off.x, off.y), lod));
        float bright = dot(clamp(faceMatrix(sum * 0.2), 0.0, 1.0), float3(0.2126, 0.7152, 0.0722));
        if (uAdapt < 1.5) {
            adapt.z = 1.0 - (1.0 - uFilm) * (1.0 - 0.45 * smoothstep(0.3, 0.85, bright));
        } else {
            adapt.y = 0.35 * (1.0 - smoothstep(0.15, 0.6, bright));
            adapt.x = 1.0 - adapt.y;
        }
    }

    float hl = 0.0;
    if (uHL < 2.5) {
        float eo = -0.5 + d;
        if (!(eo >= fw * 0.5 || cov >= 1.0)) {
            float w = (1.0 - cov) * clamp(-eo / fw + 0.5, 0.0, 1.0);
            float invS = 1.0 / max(1.0 - uKFSpread, 1e-4);
            float dd = n.x;
            float2 vv = clamp((float2(dd, -dd) - uKFSpread) * invS, 0.0, 1.0) * w;
            float2 r = vv / max(1.0 + uKFAmount * (1.0 - vv), float2(1e-4));
            hl = r.x + r.y;
        }
    }
    bool hasShiftD = false;
    float shiftD = 0.0;
    float ring = 0.0;
    if (uRingOpacity > 0.0 && cov > 0.0 && d > -22.0) {
        shiftD = sdfAt(P - float2(0.0, 8.0));
        hasShiftD = true;
        float invR = 1.0 / 5.0;
        float a1 = invR * shiftD;
        float a2 = a1 + 4.0 * invR;
        ring = clamp(erfp(a1 * 0.7071067690849304) - erfp(a2 * 0.7071067690849304), 0.0, 1.0) * cov * uRingOpacity;
    }
    float tA = 0.0;
    if (uTintA > 0.0) {
        float tintClip = clamp(0.5 - (d - uTintGrow) / fw, 0.0, 1.0);
        if (tintClip > 0.0) {
            float dt = d;
            if (uCount > 1.5) {
                dt = 1e5;
                for (int i = 0; i < 12; i++) {
                    if (float(i) >= uCount) break;
                    if (uTintOn[i] > 0.5) dt = dt > 9e4 ? supercircle(abs(P - uEl[i].xy), uEl[i].zw, uElR[i].x, uElR[i].yz).x : smin(dt, supercircle(abs(P - uEl[i].xy), uEl[i].zw, uElR[i].x, uElR[i].yz).x, uElR[i].w);
                }
            }
            tA = uTintA * tintClip * tintGrad(dt);
            // Switched-on tiles are milk glass: white up to the edge, with a hint of the backdrop.
            if (uMilk.x > 0.0) tA *= mix(uMilk.y, uMilk.z, smoothstep(0.0, uMilk.w, -d));
        }
    }
    float4 shadow = float4(0.0);
    if (cov < 1.0) {
        float amt = 0.0;
        if (uShOpacity > 0.0) {
            if (!hasShiftD) shiftD = sdfAt(P - float2(0.0, 8.0));
            amt = uShOpacity * erfp(uShInvR * shiftD);
        }
        if (cov <= 0.0 && amt < 1e-6 && hl < 1e-6 && ring < 1e-6 && tA < 1e-6) return half4(0.0);
        shadow = float4(0.0, 0.0, 0.0, 0.3 * amt);
    }

    float4 res = float4(0.0);
    if (cov > 0.0) {
        float2 dispN = n * uBackScale;
        float disp = bevel(uInnerAmt, uInnerInvH, d);
        float2 lensUV = uv + disp * dispN;
        float3 c = applyUnderTint(toStraight(sampleB(lensUV, lodFor(max(uLeastBlur, uBlurRadius * blurAt(disp + d))))));
        if (uBFEnabled > 0.5) {
            float2 off = float2(uBF.x);
            float bfRawLod = uBF.x * 4.0;
            float3 bf = applyUnderTint(toStraight((samplePrecomp(lensUV + off, uBFLod, bfRawLod) + samplePrecomp(lensUV - off, uBFLod, bfRawLod)) * 0.5));
            float3 r3 = uBF.y * min(c, bf) + uBF.z * max(c, bf) + (1.0 - uBF.y - uBF.z) * c;
            c = mix(r3, bf, uBF.w);
        }
        if (uRefrOpacity > 0.0 && d > -1.0) {
            float disp2 = bevel(uOuterAmt, uOuterInvH, d);
            float4 s2 = sampleB(uv + disp2 * dispN, lodFor(max(uLeastBlur, uBlurRadius * blurAt(disp2 + d))));
            float3 c2 = s2.rgb * step(float3(1e-4), abs(s2.rgb));
            if (uUnderTint.a > 0.0) {
                c2 = mix(c2, uUnderTint.rgb, uUnderTint.a);
            }
            c = mix(c, c2, ramp(d, -1.0, 0.0) * uRefrOpacity);
        }
        c = faceMatrix(c);
        if (uBleedOpacity > 0.0 && d < 1.0) {
            float bd = bevel(uBleedAmt, uBleedInvH, d);
            float bleedLod = uBleedLod.x + uBleedLod.y;
            float2 bleedUV = mix(lensUV, uv + bd * dispN, clamp(bleedLod * 0.5, 0.0, 1.0));
            float3 b = applyUnderTint(toStraight(samplePrecomp(bleedUV, uBleedLod, bleedLod)));
            float3 bc = float3(dot(b, uBleed0.xyz), dot(b, uBleed1.xyz), dot(b, uBleed2.xyz)) + float3(uBleed0.w, uBleed1.w, uBleed2.w);
            float f = ramp(d, 1.0, 0.0);
            float L = clamp(dot(c, float3(0.2125, 0.7154, 0.0721)), 0.0, 1.0);
            float k = uBleedDarken.x * L + uBleedDarken.y;
            float w = k * k * f;
            w = w * w * uBleedOpacity;
            c = mix(c, bc, w);
        }
        res = float4(c, 1.0);
    }

    bool hasPageSample = false;
    float3 pageSample = float3(0.0);
    res = mix(shadow, res, cov);
    res = res * (1.0 - ring) + float4(0.0, 0.0, 0.0, ring);
    if (hl > 1e-6) {
        float3 base = res.rgb;
        float a = res.a;
        float3 bgS = float3(0.0);
        if (a < 1.0) {
            if (!hasPageSample) {
                pageSample = page(uv);
                hasPageSample = true;
            }
            float3 s = pageSample;
            float3 s2 = s;
            if (uFaceMatOn > 0.0) {
                float3 f2 = faceMatrix(s);
                f2 = uKFBias < 0.0 ? min(f2, s) : max(f2, s);
                s2 = mix(s, f2, hl);
            }
            base = s2 * (1.0 - a) + base;
            bgS = s;
        }
        float3 base2 = (uKFBias * hl * (3.0 - 2.0 * base) + 1.0) * base;
        float na = (1.0 - a) * hl + a;
        res = float4(base2 - (1.0 - na) * bgS, na);
    }
    if (uClampLimit > 0.0) {
        float3 u = clamp(res.rgb / max(res.a, 1e-4), -0.75, uClampLimit);
        res.rgb = u * res.a;
    }
    res.rgb = (filmed(res.rgb / max(res.a, 1e-4), adapt.z) * adapt.x + adapt.y) * res.a;
    if (tA > 0.0) {
        float3 dst = res.rgb;
        if (res.a < 0.9999) {
            if (!hasPageSample) {
                pageSample = page(uv);
                hasPageSample = true;
            }
            dst += (1.0 - res.a) * pageSample;
        }
        res = applyLiquidTint(res, dst, tA, uTM0, uTM1, uTM2);
        // A dark backdrop turns milk glass grey. Raise what shines through and keep only its colour.
        if (uMilk.x > 0.0) res.rgb = res.a - (res.a - res.rgb) * 0.4;
    }
    if (uPrIdx >= 0.0) {
        float ci = uCount < 1.5 ? cov : clamp(0.5 - supercircle(abs(P - uPrEl.xy), uPrEl.zw, uPrElR.x, uPrElR.yz).x / fw, 0.0, 1.0);
        if (ci > 0.0) {
            float3 dst = res.rgb;
            if (res.a < 0.9999) {
                if (!hasPageSample) {
                    pageSample = page(uv);
                    hasPageSample = true;
                }
                dst += (1.0 - res.a) * pageSample;
            }
            res = applyLiquidPress(res, dst, ci, P, uPr, uPrS);
        }
    }
    if (uHL > 2.5) {
        if (d > -3.0) {
            res = applyFrostedHairline(res, cov, d, n, fw, uDensity);
        }
    } else if (uHL > 0.0 && d > -10.0) {
        float dh = d;
        float2 nh = n;
        if (uCount < 1.5 && uHLOval > 0.0) {
            float2 p = P - uEl[0].xy;
            float2 b = uEl[0].zw;
            float2 ov = float2(p.x, b.x * p.y / max(b.y, 1e-4));
            float2 ovN = dot(ov, ov) > 1e-8 ? normalize(ov) : nh;
            nh = normalize(mix(nh, ovN, uHLOval));
        }
        float X = -dh;
        float fwX = max((abs(nh.x) + abs(nh.y)) / uDensity, 1e-4);
        float c = nh.y;
        float aa = clamp(X / fwX + 0.5, 0.0, 1.0);
        float s1 = clamp(X, 0.0, 1.0);
        float s8 = clamp(X / 8.0, 0.0, 1.0);
        float pk = aa * ((s1 < 1.0 ? 0.25 : 0.0) + 0.75 * (1.0 - s1)) * clamp((1.0 - X) / fwX + 0.5, 0.0, 1.0);
        float pd = aa * (1.0 - s8) * clamp((8.0 - X) / fwX + 0.5, 0.0, 1.0);
        float K = pk * clamp((c - 0.13049) / 0.86951, 0.0, 1.0);
        float F = pk * clamp((-c - 0.13049) / 0.86951, 0.0, 1.0);
        float DK = pd * clamp((c - 0.59326) / 0.40674, 0.0, 1.0);
        float DF = pd * clamp((-c - 0.59326) / 0.40674, 0.0, 1.0);
        float H = X < -5.0 ? 0.0 : K + F + DK / (1.0 + 11.336 * (1.0 - DK)) + DF / (1.0 + 11.336 * (1.0 - DF));
        H *= uRim.x * (1.0 - 0.6 * uBoost);
        if (H > 1e-4) {
            float3 dst = res.rgb;
            if (res.a < 0.9999) {
                if (!hasPageSample) {
                    pageSample = page(uv);
                    hasPageSample = true;
                }
                dst += (1.0 - res.a) * pageSample;
            }
            res = applyLiquidHighlight2(res, dst, H, uHLM0, uHLM1, uHLM2);
        }
    }
    // Not from mochi: gives the surface visible thickness. A curved band along the edge bends in what lies
    // outside, splits it slightly into colours, and catches light on two opposite sides only.
    if (uBoost > 0.0 && cov > 0.0) {
        float X = max(-d, 0.0);
        // Controls filled with a colour stay clean. Only the light touches them.
        float solid = uMilk.x > 0.0 ? 1.0 : 1.0 - smoothstep(0.5, 0.9, tA);
        // Rounding can push this past 1, and pow() of a negative number draws black lines.
        float facing = clamp(dot(n, uLight), -1.0, 1.0);
        float t = clamp(1.0 - X / uBand.x, 0.0, 1.0);
        if (t > 0.0 && solid > 0.01) {
            float curve = 1.0 - sqrt(max(1.0 - t * t, 0.0));
            float2 bend = n * (uBand.y * (0.2 * t * t + 0.8 * curve) * uBackScale);
            float4 mid = sampleB(uv + bend, uBandLod);
            float4 far = sampleB(uv + bend * (1.0 + uRim.z), uBandLod);
            float4 near = sampleB(uv + bend * (1.0 - uRim.z), uBandLod);
            float3 lens = float3(toStraight(far).r, toStraight(mid).g, toStraight(near).b);
            // Same colours as the flat middle, so the band has no visible inner frame.
            lens = faceMatrix(lens) * (1.0 + (uBand.z - 1.0) * t * t) + uBand.w * t * t;
            lens = filmed(lens, adapt.z) * adapt.x + adapt.y;
            // The white thins out only in the curved rim. A wider fade reads as a grey ring.
            if (uMilk.x > 0.0) lens = applyLiquidTint(float4(lens, 1.0), lens, tA * (1.0 - 0.6 * t * t), uTM0, uTM1, uTM2).rgb;
            if (uMilk.x > 0.0) lens = 1.0 - (1.0 - lens) * mix(0.4, 0.62, t * t);
            // Where the backdrop ends there is nothing to bend in.
            float known = smoothstep(0.1, 0.6, min(mid.a, min(far.a, near.a)));
            res.rgb = mix(res.rgb, lens * res.a, known * min(uBoost * 1.4, 1.0) * solid * smoothstep(0.0, 0.8, t));
            res.rgb *= 1.0 - uBoost * (uMilk.x > 0.0 ? 0.14 : 0.08) * t * t * (1.0 - abs(facing)) * solid;
        }
        float power = pow(abs(facing), 3.0) * (facing > 0.0 ? 1.0 : 0.8);
        float line = 1.0 - smoothstep(0.2 * uRim.y, 2.4 * uRim.y, X);
        float bloom = exp(-X / (2.6 * uRim.y));
        float sheen = 0.07 * (1.0 - smoothstep(-0.9, 0.2, (P.y - uEl[0].y) / max(uEl[0].w, 1e-4)));
        float a = uBoost * (0.25 + 1.15 * uBoost) * (uRim.x * (line * (0.04 + 0.62 * power) + 0.22 * bloom * power) + sheen * solid);
        a = clamp(a, 0.0, 0.95) * cov;
        // Light on glass carries some of the colour behind it. Pure white reads as a drawn outline.
        float3 light = mix(float3(1.0), clamp(res.rgb * 1.5 + 0.4, 0.0, 1.0), 0.5);
        res = float4(a * light + (1.0 - a) * res.rgb, a + (1.0 - a) * res.a);
        // Light alone cannot show on white. A polished rim needs a sharp streak with darker glass beside it.
        if (uMilk.x > 0.0) {
            float arc = smoothstep(0.5, 0.97, abs(facing)) * (facing > 0.0 ? 1.0 : 0.75);
            float streak = exp(-pow((X - 1.7) / 0.6, 2.0)) * arc;
            // Dark on both sides of the streak, tinted like the backdrop so that it does not look like dirt.
            float groove = 0.7 * exp(-pow((X - 0.3) / 0.6, 2.0)) + exp(-pow((X - 3.3) / 1.0, 2.0));
            float3 shade = mix(float3(1.0), clamp(toStraight(sampleB(uv, uBandLod)).rgb * 1.2, 0.0, 1.0), 0.3);
            res.rgb *= mix(float3(1.0), shade, clamp(uBoost * groove * (0.15 + 0.85 * arc), 0.0, 1.0));
            res.rgb = mix(res.rgb, float3(res.a), min(uBoost * 1.4, 1.0) * streak);
        }
    }
    res = finalizeLiquidOutput(res);
    // The shade fades its backdrop in and out. Follow it instead of turning opaque early.
    return half4(res * uFade * clamp(roughB(uv, 2.0).a, 0.0, 1.0));
}
"""

/**
 * ColorGlass addition: the same optics for a surface that only has its own blurred background and no
 * backdrop levels. A few taps on that already smooth picture stand in for each smaller level.
 */
internal val MochiGlassDirectShader: String by lazy {
    MochiGlassShader
        .replaceFunction(
            "float4 levelS(float2 t0, float L, float s) {",
            """
    // The system hands over a coarse picture. Below this radius its pixels show up as steps.
    float r = exp2(max(L, 2.6));
    float k = r * 0.7071;
    float4 sum = float4(content.eval(clamp(t0, float2(0.5), uValid))) * 2.0;
    sum += float4(content.eval(clamp(t0 + float2(r, 0.0), float2(0.5), uValid)));
    sum += float4(content.eval(clamp(t0 - float2(r, 0.0), float2(0.5), uValid)));
    sum += float4(content.eval(clamp(t0 + float2(0.0, r), float2(0.5), uValid)));
    sum += float4(content.eval(clamp(t0 - float2(0.0, r), float2(0.5), uValid)));
    float h = r * 0.45;
    sum += float4(content.eval(clamp(t0 + float2(h, h * 0.4), float2(0.5), uValid))) * 1.5;
    sum += float4(content.eval(clamp(t0 + float2(-h * 0.4, h), float2(0.5), uValid))) * 1.5;
    sum += float4(content.eval(clamp(t0 - float2(h, h * 0.4), float2(0.5), uValid))) * 1.5;
    sum += float4(content.eval(clamp(t0 - float2(-h * 0.4, h), float2(0.5), uValid))) * 1.5;
    sum += float4(content.eval(clamp(t0 + float2(k, k), float2(0.5), uValid)));
    sum += float4(content.eval(clamp(t0 + float2(-k, k), float2(0.5), uValid)));
    sum += float4(content.eval(clamp(t0 + float2(k, -k), float2(0.5), uValid)));
    sum += float4(content.eval(clamp(t0 + float2(-k, -k), float2(0.5), uValid)));
    return sum / 16.0;
""",
        )
        .replaceFunction("float4 sampleB(float2 t0, float lod) {", "\n    return levelS(t0, clamp(lod, 0.0, uMaxLod), 1.0);\n")
        .replaceFunction("float4 roughB(float2 t0, float lod) {", "\n    return float4(content.eval(clamp(t0, float2(0.5), uValid)));\n")
        .replaceFunction("float4 samplePrecomp(float2 t0, float4 lodInfo, float rawLod) {", "\n    return levelS(t0, clamp(rawLod, 0.0, uMaxLod), 1.0);\n")
}

/**
 * ColorGlass addition: the glass for ColorOS backdrop nodes, such as the overview's clear button. The ROM
 * passes a blurred image and places it with uMatrix and uMatrixParams. Until those are filled in, only a
 * faint plate is drawn.
 */
internal val MochiGlassBackdropShader: String by lazy {
    fun String.once(old: String, new: String): String {
        val at = indexOf(old)
        check(at >= 0 && indexOf(old, at + 1) < 0) { "Glass shader changed: $old" }
        return substring(0, at) + new + substring(at + old.length)
    }
    MochiGlassDirectShader
        .replace("content.eval(", "backdropAt(")
        .once(
            "uniform shader content;",
            "uniform shader $PlatformBackdropInput;\nuniform float3x3 uMatrix;\nuniform float4 uMatrixParams;",
        )
        .once(
            "float3 toStraight(float4 v) {",
            """half4 backdropAt(float2 p) {
    float2 scale = max(uMatrixParams.xy, float2(0.0000001));
    float2 local = p + uBackOrigin * uBackScale;
    float2 mapped = (uMatrix * float3((local - uMatrixParams.zw) / scale / scale, 0.0)).xy;
    return half4($PlatformBackdropInput.eval(mapped).rgb, 1.0);
}
float3 toStraight(float4 v) {""",
        )
        .once(
            "    float2 uv = (P - uBackOrigin) * uBackScale;\n",
            """    float2 uv = (P - uBackOrigin) * uBackScale;
    if (uMatrix[0][0] == 1.0 && uMatrix[1][1] == 1.0 &&
        uMatrixParams.x == 1.0 && uMatrixParams.y == 1.0 && uMatrixParams.z == 0.0 && uMatrixParams.w == 0.0) {
        return half4(half(0.12 * cov));
    }
""",
        )
}

private fun String.replaceFunction(header: String, body: String): String {
    val start = indexOf(header)
    check(start >= 0) { "Shader function missing: $header" }
    val open = start + header.length
    // Every function here closes with a brace at the start of a line.
    val end = indexOf("\n}", open)
    return substring(0, open) + body.trimEnd('\n') + substring(end)
}
