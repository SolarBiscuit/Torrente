package com.solarbiscuit.atmosphera.torrente.water;

/**
 * Torrente's GLSL, inserted into Xenon's terrain program by AtmospheraLib. Every Torrente terrain feature registers
 * the shared declarations; their {@code #ifndef} guards make sure they are emitted once, in both stages, whichever
 * features are active (so the varyings always link). All names start with {@code torrente}.
 * <p>
 * Frame slots (see {@link WaterFeatures}): {@code torrente_Color} (rgb water colour, a shallow opacity),
 * {@code torrente_Absorb} (rgb absorption per block, a biome tint), {@code torrente_Surface} (reflection, specular,
 * ripples, texture), {@code torrente_Waves} (swell height, foam, refraction, ripple octaves),
 * {@code torrente_Caustics} (strength, cells per block, fade depth, layers), {@code torrente_Mode} (x depth mode),
 * {@code torrente_Swell} (amplitude weights of the three swell directions), {@code torrente_Light} (crest glow, rain
 * ring strength, caustic dispersion), {@code torrente_Lod} (Voxy LOD water, debug channel, sun reflection, LOD water
 * reads the reflection).
 */
final class WaterGlsl {
    private WaterGlsl() {
    }

    /** Ripple octaves the tables hold (HIGH uses 6). */
    private static final int RIPPLE_OCTAVES = 8;

    /**
     * Constant tables of the ripple octaves, the same series 0.1.9 built in its loop (float arithmetic replayed here,
     * so directions, frequencies and weights are unchanged): direction (sin, cos of the octave's angle), frequency
     * (x1.18 per octave), weight (x0.8), the summed weight of the first n octaves, and the time rate. The rate was
     * 2.0 x 1.07^i rad/s; it is now that rounded to whole cycles per hour (n x ATMOS_HOUR_CYCLE), so the hourly wrap
     * of atmos_Time.y never jumps. TORRENTE_RIP_FINE_TILT bounds the slope octaves 3+ can add (0.536 is the maximum
     * of exp(sin x - 1) cos x), for the glint gate in torrente_surfaceNormal.
     */
    private static String rippleTables() {
        StringBuilder dir = new StringBuilder();
        StringBuilder freq = new StringBuilder();
        StringBuilder weight = new StringBuilder();
        StringBuilder rate = new StringBuilder();
        StringBuilder sum = new StringBuilder("0.0");
        float iter = 0f;
        float f = 1f;
        float w = 1f;
        float tm = 2f;
        float total = 0f;
        double fineTilt = 0.0;
        for (int i = 0; i < RIPPLE_OCTAVES; i++) {
            String sep = i == 0 ? "" : ", ";
            dir.append(sep).append("vec2(").append(glsl(Math.sin(iter))).append(", ").append(glsl(Math.cos(iter))).append(')');
            freq.append(sep).append(glsl(f));
            weight.append(sep).append(glsl(w));
            rate.append(sep).append(glsl(Math.rint(tm * 3600.0 / (2.0 * Math.PI))));
            total += w;
            sum.append(", ").append(glsl(total));
            if (i >= 3 && i < 6) {
                fineTilt += 0.536 * f * w;
            }
            w *= 0.8f;
            f *= 1.18f;
            tm *= 1.07f;
            iter += 1232.399963f;
        }
        String n = Integer.toString(RIPPLE_OCTAVES);
        return "const vec2 TORRENTE_RIP_DIR[" + n + "] = vec2[" + n + "](" + dir + ");\n"
                + "const float TORRENTE_RIP_FREQ[" + n + "] = float[" + n + "](" + freq + ");\n"
                + "const float TORRENTE_RIP_W[" + n + "] = float[" + n + "](" + weight + ");\n"
                + "const float TORRENTE_RIP_RATE[" + n + "] = float[" + n + "](" + rate + ");\n"
                + "const float TORRENTE_RIP_SUM[" + (RIPPLE_OCTAVES + 1) + "] = float[" + (RIPPLE_OCTAVES + 1) + "](" + sum + ");\n"
                + "const float TORRENTE_RIP_FINE_TILT = " + glsl(fineTilt) + ";\n";
    }

    private static String glsl(double value) {
        return String.format(java.util.Locale.ROOT, "%.9g", value);
    }

    /**
     * Swell: three fixed-direction sines. The wind scales them and, since 0.2.0, shifts height towards the directions
     * that run downwind (torrente_Swell); the directions themselves never turn, so turning wind never spins the pattern.
     * Returns x height, yz slope d/dx, d/dz, in blocks. torrente_Waves.x is 0 while the waves feature is off.
     * <p>
     * Every rate on {@code atmos_Time.y} (which wraps at 3600 s) is a whole number of cycles per hour (0.1.10), so
     * nothing jumps at the wrap: swell 745 / 974 / 1490 (was 1.3 / 1.7 / 2.6 rad/s), foam 974 / 745, ripples from
     * {@link #rippleTables()}. Speeds changed by under 0.05%.
     */
    private static final String SWELL = """
            #ifndef TORRENTE_SWELL_DECL
            #define TORRENTE_SWELL_DECL
            #ifndef ATMOS_HOUR_CYCLE
            #define ATMOS_HOUR_CYCLE 0.0017453293
            #endif
            // 0.11.0: keep, the share of each of the three waves that is drawn (torrente_waveKeep; 1 in the vertex stage).
            vec3 torrente_swell(vec2 torrenteP, vec3 torrenteKept) {
                const vec2 torrenteD1 = vec2(0.8, 0.6);
                const vec2 torrenteD2 = vec2(-0.36, 0.933);
                const vec2 torrenteD3 = vec2(0.95, -0.312);
                // 0.8.0: torrente_Swell.w stretches the waves (1 as before; Nauticus: a longer, open-sea swell).
                vec3 torrenteK = vec3(0.55, 0.85, 1.6) / max(torrente_Swell.w, 0.25);
                // 0.2.0: amplitudes weighted by how far each direction runs downwind (torrente_Swell, per frame on
                // the CPU from the lib's wind axes, summing to the same height). Directions and phases never turn.
                vec3 torrenteA = vec3(0.5, 0.3, 0.2) * torrente_Swell.xyz * torrenteKept;
                vec3 torrentePh = vec3(dot(torrenteP, torrenteD1), dot(torrenteP, torrenteD2), dot(torrenteP, torrenteD3))
                        * torrenteK - atmos_Time.y * (vec3(745.0, 974.0, 1490.0) * ATMOS_HOUR_CYCLE);
                vec3 torrenteS = sin(torrentePh);
                vec3 torrenteC = torrenteA * torrenteK * cos(torrentePh);
                // 0.8.0 (Nauticus): peaked crests, 2 w^p - 1 with w = (sin + 1) / 2 (p = 1 is the plain sine), and a
                // steeper tilt of the surface (torrente_Storm.x) without more height.
                if (torrente_Storm.y > 0.0) {
                    float torrentePow = 1.0 + torrente_Storm.y;
                    vec3 torrenteW = max(torrenteS * 0.5 + 0.5, vec3(0.0));
                    torrenteC *= torrentePow * pow(torrenteW, vec3(torrentePow - 1.0));
                    torrenteS = 2.0 * pow(torrenteW, vec3(torrentePow)) - 1.0;
                }
                vec2 torrenteG = (torrenteD1 * torrenteC.x + torrenteD2 * torrenteC.y + torrenteD3 * torrenteC.z)
                        * torrente_Storm.x;
                return vec3(dot(torrenteA, torrenteS), torrenteG) * torrente_Waves.x;
            }
            vec3 torrente_swell(vec2 torrenteP) {
                return torrente_swell(torrenteP, vec3(1.0));
            }
            #endif
            """;

    /** Ripples of the water surface (fragment-stage helper, a pure function of position and time). */
    private static final String RIPPLE_HELPERS = rippleTables() + """
            // Ripple slope: octaves of exp(sin) waves with drag, after afl_ext's "very fast procedural ocean" (MIT,
            // see THIRD_PARTY_NOTICES.md), with the slope summed analytically. Runs octaves from..to-1 of the same
            // series, so a caller can run the coarse octaves, look at the result and continue (P carries the drag).
            void torrente_rippleSteps(inout vec2 torrenteP, inout vec2 torrenteGrad, int torrenteFrom, int torrenteTo) {
                for (int i = torrenteFrom; i < torrenteTo; i++) {
                    vec2 torrenteD = TORRENTE_RIP_DIR[i];
                    float torrenteF = TORRENTE_RIP_FREQ[i];
                    float torrenteX = dot(torrenteD, torrenteP) * torrenteF
                            + atmos_Time.y * (TORRENTE_RIP_RATE[i] * ATMOS_HOUR_CYCLE);
                    float torrenteDx = exp(sin(torrenteX) - 1.0) * cos(torrenteX);
                    torrenteGrad += torrenteD * (torrenteDx * torrenteF * TORRENTE_RIP_W[i]);
                    torrenteP -= torrenteD * (torrenteDx * TORRENTE_RIP_W[i] * 0.2);
                }
            }
            // Rain rings (0.2.0): atmos_rainRings and the cell hash atmos_hash22 come from AtmospheraLib (0.11.0).
            """;

    /**
     * The caustics, for the opaque passes only. 0.10.0: always read from the caustic map ({@link CausticMap}); the cells
     * worked out per pixel, which stood in for a missing map, are gone (a loop over nine cells compiled into all terrain).
     */
    private static final String CAUSTIC_HELPERS = """
            // Caustic brightness at a surface point (one layer on LOW, two on HIGH). torrenteLevel: the first layer's
            // mipmap level. torrente_CausticMap.zw: how the caustic style mixes its layers.
            float torrente_causticAt(vec2 torrenteP, float torrenteLevel) {
                float torrenteM = textureLod(torrente_CausticTex, torrenteP * torrente_CausticMap.y, torrenteLevel).r;
                if (torrente_Caustics.w > 1.5) {
                    float torrenteM2 = textureLod(torrente_CausticTex,
                            (torrenteP * 1.37 + vec2(3.1, 1.7)) * torrente_CausticMap.y, torrenteLevel + 0.454).g;
                    torrenteM = torrenteM * (1.0 - torrente_CausticMap.z - torrente_CausticMap.w)
                            + torrenteM2 * torrente_CausticMap.z + min(torrenteM, torrenteM2) * torrente_CausticMap.w;
                }
                return torrenteM;
            }
            """;

    /**
     * The water surface itself, shared by every host (Xenon terrain and Voxy LODs) so near and distant water are the
     * same function of the same inputs. A host supplies the camera-relative position, the geometric normal, the tint,
     * light, texture luma, skylight and the water thickness it could measure, and composes the result: a straight
     * colour (blended with alpha), or premultiplied colour plus "keep", the share of what lies behind that shows
     * through (refraction on Xenon, hardware blending on Voxy). The maths is the 0.1.x surface shading, unchanged.
     */
    private static final String SHADE = """
            // 0.10.0: the direction halfway to the light; safe where the two cancel out (it was a division by zero).
            vec3 torrente_halfway(vec3 torrenteL, vec3 torrenteV) {
                vec3 torrenteH = torrenteL - torrenteV;
                return torrenteH * inversesqrt(max(dot(torrenteH, torrenteH), 1e-8));
            }
            // Sun visibility (Lumis sun shadows on Xenon terrain; stays 1 on LODs and without Lumis). 0.6.0: asked for
            // once, and only where the sun's light on the water counts: it was walked for every water pixel.
            float torrente_sunVis = 1.0;
            bool torrente_sunDue = false;
            vec3 torrente_sunRel = vec3(0.0);
            vec3 torrente_sunGeo = vec3(0.0, 1.0, 0.0);
            float torrente_sunlit() {
            #ifdef ATMOS_SUN_SHADOW
                if (torrente_sunDue) {
                    torrente_sunDue = false;
                    torrente_sunVis = atmos_sunVisibility(torrente_sunRel, torrente_sunGeo);
                }
            #endif
                return torrente_sunVis;
            }
            // 0.6.0: the swell's height here, left by torrente_surfaceNormal for the crest glow.
            float torrente_swellH = 0.0;
            // 0.8.0: and its slope (blocks per block), for the crests' light on the faces turned to the eye.
            vec2 torrente_swellG = vec2(0.0);
            // 0.3.0: the planar reflection the Xenon host found for this pixel (rgb, a its weight); 0 on LODs.
            vec4 torrente_reflect = vec4(0.0);

            // 0.6.0 (T-10): the planar reflection fades into the sky view with distance, by the same curve near and on LODs.
            // Where LOD water cannot read it (torrente_Lod.w 0), it has faded out before the LODs begin: no edge there.
            float torrente_mirrorFade(float torrenteDist) {
                float torrenteFade = 1.0 - smoothstep(512.0, 1536.0, torrenteDist);
                if (atmos_Lod.w > 0.5 && torrente_Lod.w < 0.5) {
                    torrenteFade *= 1.0 - smoothstep(atmos_Lod.x * 0.5, atmos_Lod.x, torrenteDist);
                }
                return torrenteFade;
            }
            // 0.11.0: waves too fine for the distance. A pixel covers a long strip of far water seen at a low angle; where that strip holds
            // about half a wave or more, the wave cannot be drawn, it only shimmers (and its reflections with it). Each of the three
            // swell waves and the ripples fade out there, by the strip's length across that wave, so crests seen side on stay
            // longest. The same on both hosts. What was faded lives on as roughness: torrente_lost, the variance of the slope.
            float torrente_lost = 0.0;
            vec4 torrente_waveKeep(vec3 torrenteV, float torrenteDist) {
                float torrenteBpp = torrenteDist * 1.4 * atmos_Screen.y;
                float torrenteStretch = 1.0 / max(abs(torrenteV.y), 0.02);
                vec2 torrenteAlong = torrenteV.xz * inversesqrt(max(dot(torrenteV.xz, torrenteV.xz), 1e-8));
                // The directions and wave numbers of torrente_swell.
                vec3 torrenteC2 = vec3(dot(torrenteAlong, vec2(0.8, 0.6)), dot(torrenteAlong, vec2(-0.36, 0.933)),
                        dot(torrenteAlong, vec2(0.95, -0.312)));
                torrenteC2 *= torrenteC2;
                vec3 torrenteFoot = torrenteBpp * sqrt(torrenteC2 * (torrenteStretch * torrenteStretch - 1.0) + 1.0);
                vec4 torrenteWaves = vec4(torrenteFoot * vec3(0.55, 0.85, 1.6) / max(torrente_Swell.w, 0.25),
                        torrenteBpp * mix(1.0, torrenteStretch, 0.7) * 2.0) * 0.15915494;
                return 1.0 - smoothstep(vec4(0.2), vec4(0.55), torrenteWaves);
            }
            // 0.4.0: slope added by the ripples from movement (Xenon host only).
            vec2 torrente_contact = vec2(0.0);
            // Rain exposure for the rings (0.2.2): set from the column field rain top on Xenon water; -1 = use the
            // skylight test (LODs, or no field data).
            float torrente_rainSky = -1.0;
            // Normal: swell slope plus ripples on top/bottom faces, faded with distance against aliasing. V: view
            // direction (eye to fragment). On HIGH, octaves 4-6 only run where they can matter (0.1.10): near the
            // sun or moon glint, which they break into sparkles, and where they are wider than about two pixels.
            // Elsewhere they only nudged the Fresnel term. Their weight fades, so no edge shows.
            vec3 torrente_surfaceNormal(vec3 torrenteWorld, vec3 torrenteGeo, vec3 torrenteV, float torrenteDist,
                                        float torrenteSky, out bool torrenteFlat) {
                vec3 torrenteN = torrenteGeo;
                torrenteFlat = abs(torrenteGeo.y) > 0.5;
                if (torrenteFlat) {
                    vec2 torrenteSlope = vec2(0.0);
                    vec4 torrenteKeepW = torrente_waveKeep(torrenteV, torrenteDist);
                    vec4 torrenteGone = 1.0 - torrenteKeepW * torrenteKeepW;
                    if (torrente_Waves.x > 0.0) {
                        vec3 torrenteSw = torrente_swell(torrenteWorld.xz, torrenteKeepW.xyz);
                        vec3 torrenteSteep = vec3(0.275, 0.255, 0.32) * torrente_Swell.xyz
                                * (torrente_Waves.x * torrente_Storm.x / max(torrente_Swell.w, 0.25));
                        torrente_lost = 0.5 * dot(torrenteSteep * torrenteSteep, torrenteGone.xyz);
                        torrente_swellH = torrenteSw.x;
                        torrente_swellG = torrenteSw.yz;
                        torrenteSlope = torrenteSw.yz;
                    }
                    float torrenteRip = torrente_Surface.z * (1.0 + 0.6 * atmos_Time.w) / (1.0 + torrenteDist * 0.03);
                    int torrenteOct = clamp(int(torrente_Waves.w), 0, 8);
                    int torrenteCoarse = min(torrenteOct, 3);
                    float torrenteNorm = 0.3 / max(TORRENTE_RIP_SUM[torrenteOct], 1.0) * torrenteRip;
                    vec2 torrenteP = torrenteWorld.xz * 1.7;
                    vec2 torrenteG = vec2(0.0);
                    torrente_rippleSteps(torrenteP, torrenteG, 0, torrenteCoarse);
                    // 0.5.9: the fine octaves only serve the glint (inside its cone): skipped while the glint is off.
                    // 0.10.0: and from below, where no glint is drawn.
                    if (torrenteOct > torrenteCoarse && torrente_Surface.y > 0.0 && torrenteGeo.y > 0.5) {
                        vec2 torrenteS = torrenteSlope + torrenteG * torrenteNorm;
                        vec3 torrenteNc = normalize(vec3(-torrenteS.x, 1.0, -torrenteS.y)) * sign(torrenteGeo.y);
                        vec3 torrenteL = atmos_SunDir.y > -0.05 ? atmos_SunDir.xyz : -atmos_SunDir.xyz;
                        vec3 torrenteH = torrente_halfway(torrenteL, torrenteV);
                        // Glint cone: the lobe (exponent 1200) is invisible beyond about 0.11 rad from H; the fine
                        // octaves tilt the normal by at most TORRENTE_RIP_FINE_TILT times the ripple scale (slope).
                        float torrenteCone = 0.11 + TORRENTE_RIP_FINE_TILT * torrenteNorm;
                        float torrenteAng2 = 2.0 * (1.0 - dot(torrenteNc, torrenteH));
                        float torrenteFine = 1.0 - smoothstep(torrenteCone * torrenteCone,
                                1.69 * torrenteCone * torrenteCone, torrenteAng2);
                        // Pixel footprint (blocks per pixel at about 70 degrees vertical field of view): the same
                        // function on Xenon and LOD water, so the hand-over stays seamless.
                        float torrenteBpp = torrenteDist * 1.4 * atmos_Screen.y;
                        torrenteFine *= 1.0 - smoothstep(0.4, 0.8, torrenteBpp);
                        if (torrenteFine > 0.0) {
                            vec2 torrenteGf = vec2(0.0);
                            torrente_rippleSteps(torrenteP, torrenteGf, torrenteCoarse, torrenteOct);
                            torrenteG += torrenteGf * torrenteFine;
                        }
                    }
                    torrente_lost += 0.02 * torrenteRip * torrenteRip * torrenteGone.w;
                    torrenteSlope += torrenteG * (torrenteNorm * torrenteKeepW.w) + torrente_contact;
                    // Rain rings near the camera on water open to the sky (skylight as the exposure test until the
                    // lib's ColumnField gives the rain top), faded by distance and pixel footprint.
                    if (torrente_Light.y > 0.0 && torrenteDist < 40.0 && torrenteGeo.y > 0.5) {
                        float torrenteRf = torrente_Light.y
                                * (torrente_rainSky >= 0.0 ? torrente_rainSky : smoothstep(0.9, 1.0, torrenteSky))
                                * (1.0 - smoothstep(24.0, 40.0, torrenteDist))
                                * (1.0 - smoothstep(0.25, 0.5, torrenteDist * 1.4 * atmos_Screen.y * 14.0));
                        if (torrenteRf > 0.0) {
                            // 0.5.9 (T-7): half the cells ring (lib 0.13.13); Lumis's wet ground keeps them all.
                            torrenteSlope += atmos_rainRings(torrenteWorld.xz, 0.5) * torrenteRf;
                        }
                    }
                    torrenteN = normalize(vec3(-torrenteSlope.x, 1.0, -torrenteSlope.y)) * sign(torrenteGeo.y);
                }
                return torrenteN;
            }
            // Colour: style colour steered by the biome tint (vanilla water tint = 1), times the light and texture.
            vec3 torrente_scatter(vec3 torrenteTint, vec3 torrenteLight, float torrenteLuma) {
                float torrenteDetail = mix(1.0, torrenteLuma / 0.72, torrente_Surface.w);
                float torrenteBiomeMix = torrente_Mode.x > 1.5 ? 1.0 : torrente_Absorb.a;
                vec3 torrenteBiome = clamp(torrenteTint / vec3(0.247, 0.463, 0.894), 0.0, 2.0);
                vec3 torrenteWater = clamp(torrente_Color.rgb * mix(vec3(1.0), torrenteBiome, torrenteBiomeMix), 0.0, 1.0);
                // 0.5.0 (Lagoon): the water takes on the hue of the sky and fog around it (warm at sunset, grey under
                // overcast, deep blue at night); the brightness stays the light's.
                if (torrente_Light.w > 0.0) {
                    vec3 torrenteEnv = atmos_FogColor.rgb / max(dot(atmos_FogColor.rgb, vec3(0.333)), 0.04);
                    torrenteWater = mix(torrenteWater, clamp(torrenteWater * torrenteEnv, 0.0, 1.0), torrente_Light.w);
                }
                return torrenteWater * torrenteLight * torrenteDetail;
            }
            // Beer-Lambert transmittance over a view-ray thickness (grey in Bathymetry mode: its tint is the colour).
            vec3 torrente_transmittance(float torrenteThick) {
                vec3 torrenteT = exp(-torrente_Absorb.rgb * torrenteThick);
                if (torrente_Mode.x > 1.5) torrenteT = vec3(dot(torrenteT, vec3(0.333)));
                return torrenteT;
            }
            // Seen from below: Snell's window (about 48 degrees) is clear, outside it the surface reflects the water below.
            // 0.5.8 (T-4): the edge is wider (Fresnel's reflection rises well before the critical angle; same centre, so
            // Lumis's shaft window still matches), and the window fills with the water's colour with distance, as the
            // water between the eye and the surface hides it: far window patches no longer read as a clear ring.
            vec4 torrente_fromBelow(vec3 torrenteScatter, float torrenteCos, float torrenteDist) {
                float torrenteTir = 1.0 - smoothstep(0.54, 0.80, torrenteCos);
                float torrenteHaze = 1.0 - exp(-torrenteDist * 0.05);
                float torrenteFill = max(torrenteTir, torrenteHaze * 0.85);
                return vec4(mix(torrenteScatter * 1.2, atmos_FogColor.rgb, torrenteFill * 0.7), mix(0.15, 0.92, torrenteFill));
            }
            // 0.8.0 (Nauticus): smooth value noise, 0..1, on a lattice that repeats every 256 cells, so a drift of
            // whole tiles an hour keeps the hourly wrap of atmos_Time.y seamless. Integer hash, no sin().
            float torrente_hash(vec2 torrenteI) {
                uvec2 torrenteU = uvec2(ivec2(torrenteI)) & 255u; // 0.10.0: mod() may round up to 256, a seam in the noise
                uint torrenteH = torrenteU.x * 0x9E3779B1u + torrenteU.y * 0x85EBCA77u;
                torrenteH ^= torrenteH >> 15;
                torrenteH *= 0x2C1B3C6Du;
                torrenteH ^= torrenteH >> 13;
                return float(torrenteH & 0xFFFFu) / 65535.0;
            }
            float torrente_vnoise(vec2 torrenteQ) {
                vec2 torrenteI = floor(torrenteQ);
                vec2 torrenteF = torrenteQ - torrenteI;
                torrenteF = torrenteF * torrenteF * (3.0 - 2.0 * torrenteF);
                return mix(mix(torrente_hash(torrenteI), torrente_hash(torrenteI + vec2(1.0, 0.0)), torrenteF.x),
                           mix(torrente_hash(torrenteI + vec2(0.0, 1.0)), torrente_hash(torrenteI + vec2(1.0, 1.0)), torrenteF.x),
                           torrenteF.y);
            }
            // 0.8.0 (Celestial): 4 x 4 Bayer ordered-dither threshold at this pixel, 1/32 to 31/32.
            float torrente_bayer4(vec2 torrenteFrag) {
                const float torrenteM[16] = float[16](0.0, 8.0, 2.0, 10.0, 12.0, 4.0, 14.0, 6.0,
                                                      3.0, 11.0, 1.0, 9.0, 15.0, 7.0, 13.0, 5.0);
                ivec2 torrenteI = ivec2(mod(floor(torrenteFrag), 4.0));
                return (torrenteM[torrenteI.x + torrenteI.y * 4] + 0.5) / 16.0;
            }
            // 0.10.1 (Celestial): v rounded down to whole steps, each step blended over soft / 2 either side of its edge
            // (0: a hard edge). In the value's own units, so an edge is as soft near as far, whatever the pixel size.
            float torrente_softFloor(float torrenteV, float torrenteSoft) {
                float torrenteW = max(0.5 * torrenteSoft, 1e-3);
                float torrenteI = floor(torrenteV - 0.5);
                return torrenteI + smoothstep(0.5 - torrenteW, 0.5 + torrenteW, torrenteV - 0.5 - torrenteI);
            }
            // Top surface: body (transmittance), Fresnel sky reflection, sun/moon glint and shore foam, in both forms.
            void torrente_shadeTop(vec3 torrenteV, vec3 torrenteN, float torrenteCos, vec3 torrenteWorld, float torrenteSky,
                                   vec3 torrenteScatter, vec3 torrenteLight, vec3 torrenteT, float torrenteThick,
                                   bool torrenteMeasured, bool torrenteFlat,
                                   out vec4 torrenteStraight, out vec3 torrentePremul, out vec3 torrenteKeep) {
                float torrenteRain = atmos_Time.w;
                float torrenteSunUp = atmos_SunDir.y;
                vec3 torrenteL = torrenteSunUp > -0.05 ? atmos_SunDir.xyz : -atmos_SunDir.xyz;
                float torrenteLi = torrenteSunUp > -0.05 ? smoothstep(-0.05, 0.12, torrenteSunUp)
                        : 0.12 * smoothstep(0.05, 0.2, -torrenteSunUp);
                // Open sky above and no rain: what the sun's light on the water needs.
                float torrenteOpenSky = smoothstep(0.85, 1.0, torrenteSky) * (1.0 - 0.85 * torrenteRain);
                // Sunset orange to white for the sun; a cool tint for the moon (the hue of Lumis's night sun color,
                // SunModel 0.80/0.88/1.10 scaled to 1). 0.2.4: the moon glint was sunset orange. Both glints are 0
                // at the switch (sunUp = -0.05), so it never pops.
                vec3 torrenteSunCol = torrenteSunUp > -0.05
                        ? mix(vec3(1.0, 0.62, 0.35), vec3(1.0, 0.97, 0.9), smoothstep(0.0, 0.3, torrenteSunUp))
                        : vec3(0.73, 0.80, 1.0);
                // 0.5.0 (Lagoon): shallow water (high transmittance) takes the style's shallow colour, lit like the rest.
                if (torrente_Shallow.a > 0.0) {
                    float torrenteShallow = torrente_Shallow.a * dot(torrenteT, vec3(0.333));
                    vec3 torrenteRatio = clamp(torrente_Shallow.rgb / max(torrente_Color.rgb, vec3(0.03)), 0.0, 4.0);
                    torrenteScatter = mix(torrenteScatter, torrenteScatter * torrenteRatio, torrenteShallow);
                }
                // 0.8.0 (Palette): sunlight scattered inside the water towards the eye (single scattering in a slab, as
                // the premultiplied form's 1 - T below). Henyey-Greenstein phase, g = 0.6: a forward glow looking
                // towards a low sun, a little sideways; dimmed by the water the sunlight crossed on its way down, gone
                // under cover (skylight), in rain and at night. The water's own color (biome, shallows) is the albedo.
                if (torrente_Volume.x > 0.0 && torrenteLi * torrenteOpenSky > 0.001) {
                    float torrenteCosT = dot(torrenteV, torrenteL);
                    float torrenteHg = 0.64 / (12.566371 * pow(max(1.36 - 1.2 * torrenteCosT, 1e-3), 1.5));
                    vec3 torrenteSunDown = exp(-torrente_Absorb.rgb * min(torrenteThick, 32.0) * 0.35);
                    vec3 torrenteAlbedo = clamp(torrenteScatter / max(torrenteLight, vec3(0.05)), 0.0, 1.0);
                    torrenteScatter += torrenteAlbedo * torrenteSunCol * torrenteSunDown
                            * ((0.45 + 0.95 * torrenteHg) * torrenteLi * torrenteOpenSky * torrente_Volume.x);
                }
                vec3 torrenteRgb = torrenteScatter;
                float torrenteAlpha = mix(torrente_Color.a, 1.0, 1.0 - dot(torrenteT, vec3(0.333)));
                // Shallow water still shows a little of its own colour.
                vec3 torrenteTs = torrenteT * (1.0 - torrente_Color.a * 0.5);
                torrentePremul = torrenteScatter * (1.0 - torrenteTs);
                torrenteKeep = torrenteTs;
                // 0.8.0 (Celestial): three bands by how much of the bed shows (shallow, water and deep color), each with a
                // fixed share of the bed showing through. The light still sets the brightness (dark at night); the biome
                // and the sky's hue do not tint a fixed palette.
                // 0.10.1: the bands blend into each other (band_softness). The Bayer dither that broke up their edges is
                // a style's choice now, off in Celestial: seen at a low angle an edge covers a large part of the screen,
                // and the dither showed there as a checkerboard of single pixels.
                float torrenteDither = torrente_Cel.y > 0.0
                        ? (torrente_bayer4(gl_FragCoord.xy) - 0.5) * torrente_Cel.y : 0.0;
                float torrenteSoft = torrente_Volume.y;
                if (torrente_Cel.x > 0.5) {
                    float torrenteTm = dot(torrenteT, vec3(0.333)) + torrenteDither * 0.16;
                    float torrenteBw = max(0.16 * torrenteSoft, 1e-4);
                    float torrenteMid = smoothstep(0.28 - torrenteBw, 0.28 + torrenteBw, torrenteTm);
                    float torrenteTop = smoothstep(0.62 - torrenteBw, 0.62 + torrenteBw, torrenteTm);
                    float torrenteBandKeep = mix(0.25 * torrenteMid, 0.55, torrenteTop);
                    // Blended premultiplied (each color times its cover), then back to the band's own color.
                    vec3 torrenteBand = mix(mix(torrente_Deep.rgb, torrente_Color.rgb * 0.75, torrenteMid),
                            torrente_Shallow.rgb * 0.45, torrenteTop) / (1.0 - torrenteBandKeep);
                    // Mostly the light's brightness, a little of its color: a sunset warms the bands, not turns them khaki.
                    torrenteBand *= mix(vec3(atmos_lum(torrenteLight)), torrenteLight, 0.35);
                    torrenteRgb = torrenteBand;
                    torrenteAlpha = 1.0 - torrenteBandKeep;
                    torrenteKeep = vec3(torrenteBandKeep);
                    torrentePremul = torrenteBand * (1.0 - torrenteBandKeep);
                }

                // Fresnel (Schlick, F0 0.02) sky reflection; covered water reflects much less sky.
                vec3 torrenteR = reflect(torrenteV, torrenteN);
                // 0.11.0: where the waves were faded, the faces turned to the eye still tilt the reflection up, on average.
                vec3 torrenteRs = normalize(torrenteR + vec3(0.0, 1.5 * sqrt(torrente_lost), 0.0));
                // 0.3.0: where the planar reflection has data, the scene above the water instead of the sky.
                vec3 torrenteSkyCol = torrente_reflect.rgb;
                if (torrente_reflect.a < 0.999) {
                    // 0.2.5: the drawn sky (lib SkyView, from a sky mod such as Atmosphera), else the fog-to-sky blend.
                    #ifdef ATMOS_SKY_VIEW
                    vec3 torrenteOpen = atmos_skyView(torrenteRs);
                    #else
                    vec3 torrenteOpen = mix(atmos_FogColor.rgb, atmos_SkyColor.rgb, smoothstep(0.0, 0.35, torrenteRs.y));
                    #endif
                    torrenteOpen *= mix(0.12, 1.0, smoothstep(0.5, 0.95, torrenteSky));
                    torrenteSkyCol = mix(torrenteOpen, torrente_reflect.rgb, torrente_reflect.a);
                }
                float torrenteGraze = 1.0 - min(sqrt(torrenteCos * torrenteCos + torrente_lost), 1.0);
                float torrenteGraze2 = torrenteGraze * torrenteGraze;
                float torrenteF = (0.02 + 0.98 * torrenteGraze2 * torrenteGraze2 * torrenteGraze) * torrente_Surface.x;
                // 0.8.0 (Celestial): the sky reflection in steps. 0.10.1: soft ones, dithered only if the style asks.
                if (torrente_Cel.z > 0.5) {
                    torrenteF = torrente_softFloor(torrenteF * torrente_Cel.z + 0.5 + torrenteDither * 0.2, torrenteSoft)
                            / torrente_Cel.z;
                    torrenteF = clamp(torrenteF, 0.0, 1.0);
                }
                torrenteRgb = mix(torrenteRgb, torrenteSkyCol, torrenteF);
                torrenteAlpha = mix(torrenteAlpha, 1.0, torrenteF);
                torrentePremul = mix(torrentePremul, torrenteSkyCol, torrenteF);
                torrenteKeep *= 1.0 - torrenteF;

                // 0.6.0 (T-9): the sun itself in the mirror. The sky view holds no sun disc, so water showed none. Where the
                // reflected ray meets the drawn sun (lib atmos_sunMirror: its direction and size), bent by the same waves
                // as the rest of the reflection. Hidden by what the planar reflection shows in front of it, by rain
                // (0.6.3: the sky hides its sun then) and by shadow. Fresnel share times 12, capped: the sun is far brighter than the sky, so it still
                // shows where the water reflects little. Waves too fine for the distance spread it wider and dimmer.
                if (torrente_Lod.z > 0.0 && torrenteSunUp > -0.02) {
                    float torrenteFarW = length(torrenteWorld - atmos_CameraPos.xyz) * 0.03;
                    float torrenteRough = torrente_Surface.z * 0.05 * torrenteFarW / (1.0 + torrenteFarW);
                    torrenteRough = sqrt(torrenteRough * torrenteRough + torrente_lost);
                    float torrenteMirror = atmos_sunMirror(torrenteR, torrenteRough);
                    float torrenteImage = torrenteMirror;
                    // 0.10.3: the drawn sun's own light and color (lib 0.22.0): white where it is strong, its color where the waves
                    // spread it thin; the classic sun keeps the white of 0.9.3 (atmos_SunDisc.z 0).
                    vec3 torrenteLimb = vec3(1.0);
                    torrenteMirror *= min(torrenteF * 12.0, 1.0) * torrente_Lod.z * torrenteOpenSky * (1.0 - torrente_reflect.a)
                            * (1.0 - torrenteRain) * smoothstep(-0.02, 0.03, torrenteSunUp);
                    // 0.8.0 (Celestial): a hard-edged sun in the mirror, capped below full white (no gold, no sheen).
                    // 0.10.0: 0.6 (was 0.85): with the ribbon round it, it still read as a white hole in the water.
                    if (torrente_Cel.z > 0.5) {
                        // 0.10.1: its edge as soft as the bands'.
                        float torrenteMw = max(0.2 * torrenteSoft, 1e-4);
                        torrenteMirror = smoothstep(0.3 - torrenteMw, 0.3 + torrenteMw, torrenteMirror) * 0.6;
                        torrenteLimb = vec3(1.0);
                    }
                    if (torrenteMirror > 0.002) {
                        torrenteMirror *= torrente_sunlit();
                        vec3 torrenteDisc = (atmos_SunColor.w > 0.5
                                ? atmos_SunColor.rgb / max(max(atmos_SunColor.r, max(atmos_SunColor.g, atmos_SunColor.b)), 1e-3)
                                : torrenteSunCol) * torrenteLimb;
                        if (torrente_Cel.z < 0.5) {
                            torrenteDisc = mix(torrenteDisc, atmos_sunMirrorColor(torrenteImage), atmos_SunDisc.z);
                        }
                        torrenteRgb = mix(torrenteRgb, torrenteDisc, torrenteMirror);
                        torrenteAlpha = max(torrenteAlpha, torrenteMirror);
                        torrentePremul = mix(torrentePremul, torrenteDisc, torrenteMirror);
                        torrenteKeep *= 1.0 - torrenteMirror;
                    }
                }

                // Sun glint by day, a faint moon glint by night.
                // 0.4.3: seen from high above (flying), the glint widens into a soft sheen of the same energy (the
                // lobe's peak falls as it widens: normalised Blinn-Phong) instead of a hard white blob of wave facets
                // that followed the player; from the shore and a boat it stays the sharp sparkle (exponent 1200).
                // 0.5.8 (T-3): peak gain 2.0 (was 3.0); torrente_Surface.y also carries the water.sun_glint option (off by
                // default since 0.5.9; 0.6.0: nothing is worked out while it is).
                if (torrente_Surface.y > 0.0 && torrenteLi * torrenteOpenSky > 0.001) {
                    vec3 torrenteH = torrente_halfway(torrenteL, torrenteV);
                    float torrenteAbove = max(atmos_CameraPos.y - torrenteWorld.y, 0.0);
                    float torrenteExp = exp2(mix(log2(1200.0), log2(24.0), smoothstep(4.0, 32.0, torrenteAbove)));
                    float torrenteSpec = pow(max(dot(torrenteN, torrenteH), 0.0), torrenteExp) * (2.0 * (torrenteExp + 8.0) / 1208.0)
                            * torrenteLi * torrente_Surface.y * torrenteOpenSky;
                    if (torrenteSpec > 0.001) {
                        torrenteSpec *= torrente_sunlit();
                        torrenteRgb += torrenteSpec * torrenteSunCol;
                        torrenteAlpha = max(torrenteAlpha, clamp(torrenteSpec, 0.0, 1.0));
                        torrentePremul += torrenteSpec * torrenteSunCol;
                    }
                }

                // 0.8.0 (Celestial): the stepped highlight, a ribbon of sun (moon at night) light on the waves in hard
                // steps. Drawn whatever the sun_glint option says: it is the style's look, not an extra sparkle.
                // 0.10.0: softer. It was a wide lobe (exponent 60) added at up to 0.8 onto water that is already bright, so
                // by day it clipped to white ovals, round because the waves hardly bent it. Now it is narrower, bent more by
                // the waves (it breaks into dashes), mixed towards the sun's color, which it cannot pass, and weaker the
                // steeper the view: the ribbon belongs to the low sun.
                if (torrente_Cel.z > 0.5 && torrenteLi * torrenteOpenSky > 0.001) {
                    vec3 torrenteNr = normalize(vec3(torrenteN.x * 2.2, torrenteN.y, torrenteN.z * 2.2));
                    float torrenteRib = pow(max(dot(torrenteNr, torrente_halfway(torrenteL, torrenteV)), 0.0), 160.0);
                    // 0.10.1: soft steps; past the last step the light stays level.
                    torrenteRib = clamp(torrente_softFloor(torrenteRib * 1.25 * torrente_Cel.z, torrenteSoft) / torrente_Cel.z,
                            0.0, 1.0);
                    torrenteRib *= 0.45 * (1.0 - 0.6 * smoothstep(0.3, 0.8, torrenteCos)) * torrenteLi * torrenteOpenSky;
                    if (torrenteRib > 0.001) {
                        torrenteRib *= torrente_sunlit();
                        torrenteRgb = mix(torrenteRgb, torrenteSunCol, torrenteRib);
                        torrenteAlpha = max(torrenteAlpha, torrenteRib);
                        torrentePremul = mix(torrentePremul, torrenteSunCol, torrenteRib);
                        torrenteKeep *= 1.0 - torrenteRib;
                    }
                }

                // Crest glow (0.2.0): looking towards a low sun, light shines through the thin tops of the swell.
                // Forward lobe pow(V.L, 4) x crest height x grazing view, in the water colour.
                float torrenteToSun = max(dot(torrenteV, torrenteL), 0.0);
                if (torrente_Light.x > 0.0 && torrenteSunUp > -0.05 && torrenteToSun > 0.3 && torrenteFlat && torrente_Waves.x > 0.0) {
                    float torrenteHn = torrente_swellH / max(torrente_Waves.x, 1e-4);
                    float torrenteToSun2 = torrenteToSun * torrenteToSun;
                    float torrenteGlow = torrenteToSun2 * torrenteToSun2 * smoothstep(0.15, 0.85, torrenteHn) * (1.0 - torrenteCos)
                            * torrenteLi * torrente_Light.x * torrenteOpenSky;
                    // 0.8.0: a style that colors its crests (crest_mix > 0) lights only the side of each crest turned to
                    // the eye, where the light leaves the thin water, so the glow runs along the crests instead of
                    // sitting on their tops as round spots.
                    if (torrente_Crest.a > 0.0) {
                        vec2 torrenteVh = normalize(torrenteV.xz + vec2(1e-5, 0.0));
                        float torrenteFace = dot(torrente_swellG, torrenteVh)
                                / max(torrente_Waves.x * max(torrente_Storm.x, 1.0), 1e-4);
                        torrenteGlow *= mix(1.0, smoothstep(0.04, 0.3, torrenteFace), torrente_Crest.a);
                    }
                    if (torrenteGlow > 0.001) {
                        // 0.8.0: a style may give the crests their own color (Nauticus: green) and strength.
                        vec3 torrenteGlowCol = mix(torrente_Color.rgb, torrente_Crest.rgb, torrente_Crest.a) * torrenteSunCol
                                * (1.6 * torrente_Storm.w * torrenteGlow * torrente_sunlit());
                        torrenteRgb += torrenteGlowCol;
                        torrentePremul += torrenteGlowCol;
                    }
                }

                // 0.8.0 (Nauticus): whitecaps out on open water. Foam lanes along the wind, broken into flecks that
                // drift downwind, and ragged foam on the swell's highest crests; more in wind, rain and thunder. Where
                // a lane is under about two pixels (by depth, the same on both hosts), its average cover takes over, so
                // far water does not shimmer. Rates are whole cycles (or noise tiles) per hour.
                if (torrente_Storm.z > 0.0 && torrenteFlat && torrenteN.y > 0.0) {
                    vec2 torrenteWd = dot(atmos_Wind.xy, atmos_Wind.xy) > 1e-6 ? normalize(atmos_Wind.xy) : vec2(0.8, 0.6);
                    float torrenteU = dot(torrenteWorld.xz, torrenteWd);
                    float torrenteVw = dot(torrenteWorld.xz, vec2(-torrenteWd.y, torrenteWd.x));
                    float torrenteTh = atmos_Time.y * ATMOS_HOUR_CYCLE;
                    float torrenteHour = atmos_Time.y * (1.0 / 3600.0);
                    float torrenteBpp = 1.4 * atmos_Screen.y / max(gl_FragCoord.w, 1e-4);
                    float torrenteSharp = 1.0 - smoothstep(0.05, 0.25, torrenteBpp);
                    // Gusts: streaks gather in patches tens of blocks wide, so the lanes never form an even hatching.
                    float torrenteGust = sin(torrenteU * 0.031 + torrenteVw * 0.047 - torrenteTh * 27.0)
                            * sin(torrenteVw * 0.023 - torrenteU * 0.017) * 0.5 + 0.5;
                    // The noise only runs where it shows (near, in a gust; on a crest): it is most of the cost.
                    float torrenteStreak = 0.0;
                    if (torrenteSharp > 0.0 && torrenteGust > 0.25) {
                        // Lanes: noise stretched 12 to 1 along the wind (cells 8 blocks long, 0.7 across), so the foam
                        // lies in lanes of varying width and length; it drifts downwind 512 cells an hour (about 1.2
                        // blocks a second; whole tiles, so the wrap holds).
                        float torrenteLane = torrente_vnoise(vec2(torrenteU * 0.12 - torrenteHour * 512.0, torrenteVw * 1.4));
                        if (torrenteLane > 0.7) {
                            // Broken along their length by rounder noise (cells 3 blocks long) that drifts a little
                            // slower, so the lanes come apart into flecks and re-form instead of running on as lines.
                            float torrenteFleck = torrente_vnoise(vec2(torrenteU * 0.33 - torrenteHour * 1280.0,
                                    torrenteVw * 0.9) + vec2(91.0, 43.0));
                            torrenteStreak = smoothstep(0.7, 0.88, torrenteLane) * smoothstep(0.3, 0.7, torrenteFleck)
                                    * smoothstep(0.25, 0.65, torrenteGust);
                        }
                    }
                    // Crest foam: ragged patches on the highest swell, broken by coarser noise that drifts slowly.
                    float torrenteHn = torrente_Waves.x > 0.0 ? torrente_swellH / torrente_Waves.x : 0.0;
                    float torrenteCap = 0.0;
                    if (torrenteHn > 0.5) {
                        float torrenteBreak = torrente_vnoise(vec2(torrenteU * 0.45 - torrenteHour * 256.0, torrenteVw * 0.8)
                                + vec2(53.0, 7.0));
                        torrenteCap = smoothstep(0.5, 0.85, torrenteHn) * smoothstep(0.55, 0.85, torrenteBreak);
                    }
                    float torrenteWindy = clamp(0.25 + 0.9 * atmos_Wind.z + 0.5 * atmos_Time.w + 0.4 * atmos_CameraPos.w,
                            0.0, 1.5);
                    float torrenteCaps = clamp((mix(0.03, 0.4 * torrenteStreak, torrenteSharp) + 0.5 * torrenteCap)
                            * torrenteWindy * torrente_Storm.z, 0.0, 0.85);
                    vec3 torrenteCapCol = vec3(0.8, 0.86, 0.86) * torrenteLight;
                    torrenteRgb = mix(torrenteRgb, torrenteCapCol, torrenteCaps);
                    torrentePremul = mix(torrentePremul, torrenteCapCol, torrenteCaps);
                    torrenteAlpha = max(torrenteAlpha, torrenteCaps);
                    torrenteKeep *= 1.0 - torrenteCaps;
                }

                // 0.8.0 (Celestial): a dark ink rim along the waterline and rings that run out from the shore through
                // shallow water (1620 a world hour, so the hourly wrap holds). 0.10.0: the rim is a thin line of the
                // style's own water color, gone with distance. It was near-black over 0.16 blocks, four times darker than
                // the water beside it, and read as a hard shadow along every shore.
                if (torrente_Deep.a > 0.0 && torrenteMeasured && torrenteFlat) {
                    float torrenteVd = torrenteThick * abs(torrenteV.y);
                    // 0.10.1: the rings' edges as soft as the bands' (a ring is 0.24 of a cycle wide).
                    float torrenteRw = max(0.12 * torrenteSoft, 1e-4);
                    float torrenteRing = (1.0 - smoothstep(0.12 - torrenteRw, 0.12 + torrenteRw,
                            abs(fract(torrenteVd * 1.15 - atmos_Time.y * 0.45 + 0.62) - 0.5)))
                            * (1.0 - smoothstep(0.8, 2.4, torrenteVd)) * smoothstep(0.16, 0.3, torrenteVd)
                            * 0.6 * torrente_Deep.a;
                    vec3 torrenteRingCol = mix(torrente_Shallow.rgb, vec3(1.0), 0.5) * torrenteLight;
                    torrenteRgb = mix(torrenteRgb, torrenteRingCol, torrenteRing);
                    torrentePremul = mix(torrentePremul, torrenteRingCol, torrenteRing);
                    torrenteAlpha = max(torrenteAlpha, torrenteRing);
                    torrenteKeep *= 1.0 - torrenteRing;
                    float torrenteInk = (1.0 - smoothstep(0.03, 0.07, torrenteVd)) * torrente_Deep.a
                            * (1.0 - smoothstep(24.0, 64.0, 1.0 / max(gl_FragCoord.w, 1e-4)));
                    vec3 torrenteInkCol = torrente_Color.rgb * 0.55 * torrenteLight;
                    torrenteRgb = mix(torrenteRgb, torrenteInkCol, torrenteInk);
                    torrentePremul = mix(torrentePremul, torrenteInkCol, torrenteInk);
                    torrenteAlpha = max(torrenteAlpha, torrenteInk);
                    torrenteKeep *= 1.0 - torrenteInk;
                }

                // Shore foam where the water above the floor is very shallow.
                if (torrenteMeasured && torrenteFlat && torrente_Waves.y > 0.0) {
                    float torrenteVert = torrenteThick * abs(torrenteV.y);
                    float torrenteNoise = 0.55 + 0.45 * sin(torrenteWorld.x * 3.1 + torrenteWorld.z * 2.3 + atmos_Time.y * (974.0 * ATMOS_HOUR_CYCLE))
                            * sin(torrenteWorld.z * 3.7 - torrenteWorld.x * 1.9 - atmos_Time.y * (745.0 * ATMOS_HOUR_CYCLE));
                    float torrenteFoam = (1.0 - smoothstep(0.0, 0.5, torrenteVert)) * torrenteNoise * torrente_Waves.y;
                    vec3 torrenteFoamCol = vec3(0.92) * torrenteLight;
                    torrenteRgb = mix(torrenteRgb, torrenteFoamCol, torrenteFoam);
                    torrenteAlpha = max(torrenteAlpha, torrenteFoam);
                    torrentePremul = mix(torrentePremul, torrenteFoamCol, torrenteFoam);
                    torrenteKeep *= 1.0 - torrenteFoam;
                }
                torrenteStraight = vec4(torrenteRgb, clamp(torrenteAlpha, 0.0, 1.0));
            }
            // Diagnostics (debug_channel): one shading input as colour, identical on both hosts.
            bool torrente_debug(vec3 torrenteTint, vec3 torrenteLight, float torrenteLuma, float torrenteThick,
                                vec3 torrenteKeep, out vec3 torrenteOut) {
                int torrenteChannel = int(torrente_Lod.y + 0.5);
                torrenteOut = vec3(0.0);
                if (torrenteChannel == 1) torrenteOut = torrenteTint;
                else if (torrenteChannel == 2) torrenteOut = torrenteLight;
                else if (torrenteChannel == 3) torrenteOut = vec3(torrenteLuma);
                else if (torrenteChannel == 4) torrenteOut = vec3(clamp(torrenteThick / 32.0, 0.0, 1.0));
                else if (torrenteChannel == 5) torrenteOut = torrenteKeep;
                return torrenteChannel != 0;
            }
            """;

    /**
     * 0.9.0: the water's shared shading as one guarded block. 0.9.2: only the water uses it; the puddles have a film of
     * their own ({@link #puddles}).
     */
    private static final String SHADE_DECL = """
            #ifndef TORRENTE_SHADE_DECL
            #define TORRENTE_SHADE_DECL
            """ + SWELL + RIPPLE_HELPERS + SHADE + """
            #endif
            """;

    /**
     * 0.9.0: puddle declarations. {@code TORRENTE_PUDDLES} and {@code torrente_puddleCover} (the film's share at this
     * pixel, 0 elsewhere) are for Lumis, whose wet sheen runs after this and leaves the film to it. 0.9.2: a small value
     * noise of its own instead of the water's whole shading, which cost opaque terrain about 0.05 ms at 1440p even with
     * no puddle drawn (a larger program for every pixel).
     */
    static final String FRAG_DECL_PUDDLES = """
            #ifndef TORRENTE_PUDDLE_DECL
            #define TORRENTE_PUDDLE_DECL
            #define TORRENTE_PUDDLES
            float torrente_puddleCover = 0.0;
            // Value noise 0..1 on a lattice that repeats every 256 cells (integer hash, no sin()).
            float torrente_puddleHash(vec2 torrenteI) {
                uvec2 torrenteU = uvec2(ivec2(torrenteI)) & 255u;
                uint torrenteH = torrenteU.x * 0x9E3779B1u + torrenteU.y * 0x85EBCA77u;
                torrenteH ^= torrenteH >> 15;
                torrenteH *= 0x2C1B3C6Du;
                torrenteH ^= torrenteH >> 13;
                return float(torrenteH & 0xFFFFu) / 65535.0;
            }
            float torrente_puddleNoise(vec2 torrenteQ) {
                vec2 torrenteI = floor(torrenteQ);
                vec2 torrenteF = torrenteQ - torrenteI;
                torrenteF = torrenteF * torrenteF * (3.0 - 2.0 * torrenteF);
                return mix(mix(torrente_puddleHash(torrenteI), torrente_puddleHash(torrenteI + vec2(1.0, 0.0)), torrenteF.x),
                           mix(torrente_puddleHash(torrenteI + vec2(0.0, 1.0)), torrente_puddleHash(torrenteI + vec2(1.0, 1.0)), torrenteF.x),
                           torrenteF.y);
            }
            #endif
            """;

    /**
     * 0.9.0 "Puddles": fragment stage, solid and cutout passes, on top faces with the puddle bit where rain reaches.
     * World-space noise against the cover (torrente_Puddle.x) shapes the puddles, so the same places fill first; around
     * each, a damp rim. 0.9.2: the film is its own, smaller shading: the darkened ground with a trace of the style's
     * color, the Fresnel sky by the style's reflection strength, the sun's mirror image and rain rings. It was the
     * water's whole top surface (torrente_shadeTop), which made every opaque pixel's program larger and slower even where
     * no puddle was drawn. Sky only, no planar reflection: the mirror is drawn after the opaque terrain.
     */
    static String puddles(String puddleBit) {
        return """
                    if (%s(v_AtmosLightBits) != 0u && torrente_Puddle.x > 0.003 && atmos_FaceNormal.y > 0.9) {
                        vec3 torrenteRel = v_AtmosRelPos;
                        float torrenteDist = length(torrenteRel);
                        // Within the column field's window (it reads only near the camera), and gone before the LODs.
                        float torrenteNear = 1.0 - smoothstep(96.0, 112.0, torrenteDist);
                        if (atmos_Lod.w > 0.5) {
                            torrenteNear *= 1.0 - smoothstep(atmos_Lod.x - 24.0, atmos_Lod.x, torrenteDist);
                        }
                        float torrenteOpen = 0.0;
                #ifdef ATMOS_COLUMN_FIELD
                        // Rain reaches the face: it is at or above its column's rain top (a roof or a carpet over it
                        // keeps it dry). 0.9.5: trees and huge mushrooms let the rain through (it drips from the leaves),
                        // so puddles form under them too; with lib 0.17.7 or older they keep the ground dry.
                #ifdef ATMOS_RAIN_CANOPY
                        float torrenteTop = atmos_rainTopUnderCanopy(torrenteRel + vec3(0.0, 0.5, 0.0));
                #else
                        float torrenteTop = atmos_rainTop(torrenteRel + vec3(0.0, 0.5, 0.0));
                #endif
                        float torrenteY = torrenteRel.y + atmos_CameraPos.y;
                        torrenteOpen = torrenteTop > -1e8 ? smoothstep(torrenteTop - 0.25, torrenteTop + 0.05, torrenteY) : 0.0;
                #endif
                        float torrenteHere = torrenteNear * torrenteOpen;
                        if (torrenteHere > 0.003) {
                            vec3 torrenteWorld = atmos_worldPos(torrenteRel);
                            float torrenteNoise = 0.65 * torrente_puddleNoise(torrenteWorld.xz * 0.35)
                                    + 0.35 * torrente_puddleNoise(torrenteWorld.xz * 1.1 + vec2(37.0, 11.0));
                            // 0.9.1: about a third of the open ground at full rain (0.55 covered well over half).
                            float torrenteLevel = 1.0 - 0.45 * min(torrente_Puddle.x, 2.0); // 0.10.0: the option's whole range (was 1.6)
                            float torrenteFilm = smoothstep(torrenteLevel, torrenteLevel + 0.04, torrenteNoise) * torrenteHere;
                            float torrenteDamp = smoothstep(torrenteLevel - 0.08, torrenteLevel, torrenteNoise) * torrenteHere;
                            torrente_puddleCover = torrenteFilm;
                            diffuseColor.rgb *= 1.0 - 0.25 * torrenteDamp;
                            if (torrenteFilm > 0.003) {
                                vec3 torrenteV = torrenteRel / max(torrenteDist, 1e-3);
                                vec2 torrenteSlope = vec2(0.0);
                                if (torrente_Puddle.y > 0.01 && torrenteDist < 24.0) {
                                    torrenteSlope = atmos_rainRings(torrenteWorld.xz, 1.0)
                                            * (torrente_Puddle.y * (1.0 - smoothstep(12.0, 24.0, torrenteDist)));
                                }
                                vec3 torrenteN = normalize(vec3(-torrenteSlope.x, 1.0, -torrenteSlope.y));
                                float torrenteCos = clamp(dot(-torrenteV, torrenteN), 0.0, 1.0);
                                // How lit the ground is (as Lumis's wet sheen reads it): the film's color is lit like it.
                                float torrenteLit = clamp(atmos_lum(diffuseColor.rgb) * 2.5, 0.0, 1.0);
                                vec3 torrenteR = reflect(torrenteV, torrenteN);
                #ifdef ATMOS_SKY_VIEW
                                vec3 torrenteSky = atmos_skyView(torrenteR);
                #else
                                vec3 torrenteSky = mix(atmos_FogColor.rgb, atmos_SkyColor.rgb, smoothstep(0.0, 0.35, torrenteR.y));
                #endif
                                float torrenteG = 1.0 - torrenteCos;
                                float torrenteF = (0.02 + 0.98 * torrenteG * torrenteG * torrenteG * torrenteG * torrenteG)
                                        * torrente_Surface.x;
                                // A trace of the style's color in the film (its shallow opacity), over the ground.
                                vec3 torrenteRgb = mix(diffuseColor.rgb, torrente_Color.rgb * torrenteLit, 0.12 * torrente_Color.a);
                                torrenteRgb = mix(torrenteRgb, torrenteSky, torrenteF);
                                // The sun's mirror image (water.sun_reflection, as on the water), gone in rain and shade.
                                if (torrente_Lod.z > 0.0 && atmos_SunDir.y > -0.02) {
                                    float torrenteImage = atmos_sunMirror(torrenteR, 0.01);
                                    float torrenteSun = torrenteImage * min(torrenteF * 12.0, 1.0)
                                            * torrente_Lod.z * (1.0 - atmos_Time.w) * smoothstep(-0.02, 0.03, atmos_SunDir.y);
                #ifdef LUMIS_SUN_SEEN
                                    torrenteSun *= lumis_sunSeen; // 0.11.9: as the caustics
                #elif defined(ATMOS_SUN_SHADOW)
                                    if (torrenteSun > 0.002) {
                                        torrenteSun *= atmos_sunVisibility(torrenteRel, vec3(0.0, 1.0, 0.0));
                                    }
                #endif
                                    vec3 torrenteDisc = atmos_SunColor.w > 0.5
                                            ? atmos_SunColor.rgb / max(max(atmos_SunColor.r, max(atmos_SunColor.g, atmos_SunColor.b)), 1e-3)
                                            : vec3(1.0, 0.97, 0.9);
                                    torrenteDisc = mix(torrenteDisc, atmos_sunMirrorColor(torrenteImage), atmos_SunDisc.z);
                                    torrenteRgb = mix(torrenteRgb, torrenteDisc, torrenteSun);
                                }
                                diffuseColor.rgb = mix(diffuseColor.rgb, torrenteRgb, torrenteFilm);
                            }
                        }
                    }
                """.formatted(puddleBit);
    }

    static final String VERT_DECL = """
            #ifndef TORRENTE_VERT_DECL
            #define TORRENTE_VERT_DECL
            out float torrente_vSky;
            out vec3 torrente_vTint;
            out vec3 torrente_vLight;
            """ + SWELL + """
            #endif
            """;

    /** After v_Color: raw skylight (depth proxy), biome tint and lightmap colour, kept apart for the water shading. */
    static final String VERT_POST_LIGHT = """
            #ifndef TORRENTE_VERT_OUT
            #define TORRENTE_VERT_OUT
                torrente_vSky = clamp(float(_vert_tex_light_coord.y & 255) / 240.0, 0.0, 1.0);
                torrente_vTint = _vert_color.rgb;
                torrente_vLight = _sample_lightmap(u_LightTex, _vert_tex_light_coord).rgb;
            #endif
            """;

    static final String FRAG_DECL = """
            #ifndef TORRENTE_FRAG_DECL
            #define TORRENTE_FRAG_DECL
            in float torrente_vSky;
            in vec3 torrente_vTint;
            in vec3 torrente_vLight;
            """ + SHADE_DECL + """
            #endif
            """;

    /** 0.6.0: the waves' vertex stage alone (with water shading off it needs none of the shading's varyings). */
    static final String VERT_DECL_WAVES = SWELL;

    /**
     * 0.6.0: solid and cutout terrain (caustics) reads the raw skylight only. It used to declare the water surface's tint
     * and lightmap varyings and its whole shading too.
     */
    static final String VERT_DECL_CAUSTICS = """
            out float torrente_vSky;
            """;

    static final String VERT_POST_LIGHT_CAUSTICS = """
                torrente_vSky = clamp(float(_vert_tex_light_coord.y & 255) / 240.0, 0.0, 1.0);
            """;

    static final String FRAG_DECL_CAUSTICS = """
            in float torrente_vSky;
            uniform sampler2D torrente_CausticTex;
            """ + CAUSTIC_HELPERS;

    /** Waves: vertex stage, translucent pass. Only top-surface heights move (see TORRENTE-DESIGN.md). */
    static String waves(String surface) {
        return """
                    if (%s(atmos_MaterialBits) != 0u) {
                        vec3 torrenteWorld = atmos_worldPos(position);
                        float torrenteFrac = fract(torrenteWorld.y);
                        if (torrenteFrac > 0.02 && torrenteFrac < 0.98) {
                            position.y += torrente_swell(torrenteWorld.xz).x;
                        }
                    }
                """.formatted(surface);
    }

    /** Caustics: fragment stage, solid and cutout passes, on blocks with the submerged bit. */
    static String caustics(String submerged) {
        return """
                    // 0.10.0: the pixel's size on the surface, for the map's mipmap level. Taken outside the branch, where
                    // derivatives are defined; the same two the lib takes for atmos_FaceNormal.
                    vec3 torrenteCausticDx = dFdx(v_AtmosRelPos);
                    vec3 torrenteCausticDy = dFdy(v_AtmosRelPos);
                    if (%s(v_AtmosMaterialBits) != 0u) {
                        float torrenteDepth = -1.0;
                        // Face normal towards the eye, shared with the other features (the lib computes it once at the
                        // top of main(), 0.1.10): light from above, so downward faces get none and walls less.
                        vec3 torrenteFace = atmos_FaceNormal;
                        // 0.2.0: the sun (moon at night) refracted into the water (n = 1.33): the light that makes the
                        // pattern. Faces are lit by their angle to it, so walls facing away and undersides get none.
                        vec3 torrenteLs = atmos_SunDir.y > -0.05 ? atmos_SunDir.xyz : -atmos_SunDir.xyz;
                        vec2 torrenteLh = torrenteLs.xz * (1.0 / 1.33);
                        vec3 torrenteLw = vec3(torrenteLh.x, sqrt(max(1.0 - dot(torrenteLh, torrenteLh), 0.0)), torrenteLh.y);
                        float torrenteK = torrente_CausticMap.x * atmos_SunDir.w * (1.0 - 0.7 * atmos_Time.w) * torrente_Caustics.x
                                * clamp(dot(torrenteFace, torrenteLw) * 1.25, 0.0, 1.0);
                        // 0.6.0: the column field is read only where the face is lit at all (every factor below is at most 1,
                        // and nothing under 0.003 is drawn).
                        if (torrenteK > 0.003) {
                            // Depth below the water surface: skylight proxy (15 - skylight), or since 0.2.1 the exact
                            // depth from the lib's column field where the column is known. Sampled half a block out
                            // along the face, so a wall reads the water column it faces. No water above the point, or
                            // rock between it and the surface (lit caves, overhangs, dry shore): no caustics.
                            torrenteDepth = 15.0 - torrente_vSky * 15.0;
                #ifdef ATMOS_COLUMN_FIELD
                            vec3 torrenteProbe = v_AtmosRelPos + torrenteFace * 0.5;
                            vec4 torrenteColumn = atmos_columnRaw(torrenteProbe);
                            if (atmos_columnKnown(torrenteColumn)) {
                                float torrenteY = atmos_worldPos(v_AtmosRelPos).y;
                                bool torrenteCovered = torrenteY + 0.1 < atmos_columnY(torrenteColumn.r);
                                torrenteDepth = torrenteColumn.g > 0.5 && !torrenteCovered
                                        ? atmos_columnY(torrenteColumn.g) - torrenteY : -1.0;
                            }
                #endif
                            // 0.5.9 (T-6): none under one block of water (a floor there reads about 0.875), nearly full
                            // under two (was smoothstep(0.4, 1.6), about 0.31 under one block).
                            torrenteK *= smoothstep(1.0, 1.9, torrenteDepth)
                                    * (1.0 - smoothstep(torrente_Caustics.z * 0.45, torrente_Caustics.z, torrenteDepth));
                        }
                        // Voxy LOD seabeds have no caustics: fade them out before the LOD transition starts
                        if (atmos_Lod.w > 0.5 && torrenteK > 0.003) {
                            torrenteK *= 1.0 - smoothstep(atmos_Lod.x - 24.0, atmos_Lod.x, length(v_AtmosRelPos));
                        }
                #ifdef LUMIS_SUN_SEEN
                        // 0.11.9: Lumis's sun shading has just worked it out for this point and face. A call of its own put the
                        // whole shadow code into every opaque pixel's program once more, on dry land too.
                        torrenteK *= lumis_sunSeen;
                #elif defined(ATMOS_SUN_SHADOW)
                        if (torrenteK > 0.003) {
                            torrenteK *= atmos_sunVisibility(v_AtmosRelPos, torrenteFace);
                        }
                #endif
                        if (torrenteK > 0.003) {
                            // The pattern lives on the surface: follow the refracted sun ray up to it (depth from the
                            // skylight proxy), P_s = P + L (depth / L.y). It moves with the sun and lines up with the
                            // shadows; walls get a proper slice of it.
                            vec3 torrenteW = atmos_worldPos(v_AtmosRelPos);
                            vec2 torrenteSurf = torrenteW.xz + torrenteLw.xz * (torrenteDepth / max(torrenteLw.y, 0.5));
                            vec2 torrenteP = torrenteSurf * torrente_Caustics.y;
                            // log2 of the map's texels in a pixel (16 a cell), between its long and its short side.
                            float torrenteLevel = max(0.25 * log2(max(dot(torrenteCausticDx, torrenteCausticDx)
                                    * dot(torrenteCausticDy, torrenteCausticDy), 1e-24)) + log2(16.0 * torrente_Caustics.y), 0.0);
                            vec3 torrenteC3 = vec3(torrente_causticAt(torrenteP, torrenteLevel));
                            if (torrente_Light.z > 0.5) {
                                // Dispersion (HIGH, optional): red and blue focus a little apart, more with depth.
                                vec2 torrenteSpread = torrenteLw.xz * (0.012 * torrenteDepth) * torrente_Caustics.y
                                        + vec2(0.004 * torrenteDepth);
                                torrenteC3.r = torrente_causticAt(torrenteP + torrenteSpread, torrenteLevel);
                                torrenteC3.b = torrente_causticAt(torrenteP - torrenteSpread, torrenteLevel);
                            }
                            diffuseColor.rgb *= 1.0 + torrenteC3 * torrenteC3 * torrenteK * vec3(1.5, 1.65, 1.7) * torrente_CausticTint.rgb;
                        }
                    }
                """.formatted(submerged);
    }

    /**
     * Water surface on Xenon: fragment stage, translucent pass, on fluid quads with the surface bit. Replaces
     * diffuseColor (before fog). Refraction code is compiled in only while the refraction feature is active
     * ({@code refractionMacro}) and the scene colour copy exists. The shading itself is {@link #SHADE}.
     */
    static String surface(String surface, String refractionMacro, String mirrorMacro, String ripplesMacro) {
        return """
                    if (%1$s(v_AtmosMaterialBits) != 0u) {
                        vec3 torrenteRel = v_AtmosRelPos;
                        float torrenteDist = max(length(torrenteRel), 1e-3);
                        vec3 torrenteV = torrenteRel / torrenteDist;
                        vec3 torrenteGeo = atmos_FaceNormal; // 0.10.0: the lib's, turned to the eye and safe on edge-on faces
                        vec3 torrenteWorld = atmos_worldPos(torrenteRel);
                    #ifdef ATMOS_COLUMN_FIELD
                        // 0.2.2: rain reaches the surface when nothing stands above it (the rain top of a water
                        // column is its surface; under a roof or a tree it is higher). 0.6.0: only where rings are drawn.
                        // 0.9.7: under a tree's leaves or a mushroom cap the rain goes on down (lib 0.17.8 canopy depth).
                        if (torrente_Light.y > 0.0 && torrenteDist < 40.0 && torrenteGeo.y > 0.5) {
                    #ifdef ATMOS_RAIN_CANOPY
                            float torrenteRainTop = atmos_rainTopUnderCanopy(torrenteRel);
                    #else
                            float torrenteRainTop = atmos_rainTop(torrenteRel);
                    #endif
                            torrente_rainSky = torrenteRainTop > -1e8
                                    ? smoothstep(torrenteRainTop - 0.6, torrenteRainTop - 0.2, torrenteRel.y + atmos_CameraPos.y)
                                    : -1.0;
                        }
                    #endif
                    #ifdef %4$s
                        // 0.4.0: rings from things moving through the water (a 32x32-block grid round the camera).
                        // 0.5.3: from under the surface too (the normal is turned towards the viewer there).
                        if (torrente_Ripple.z > 0.0 && abs(torrenteGeo.y) > 0.5) {
                            vec2 torrenteRuv = (torrenteRel.xz - torrente_Ripple.xy) * (1.0 / 32.0);
                            vec2 torrenteRe = abs(torrenteRuv - 0.5) * 2.0;
                            float torrenteRf = 1.0 - smoothstep(0.8, 1.0, max(torrenteRe.x, torrenteRe.y));
                            if (torrenteRf > 0.0) {
                                torrente_contact = textureLod(torrente_RippleTex, torrenteRuv, 0.0).ba
                                        * (4.0 * torrente_Ripple.z * torrenteRf);
                            }
                        }
                    #endif
                        bool torrenteFlat;
                        vec3 torrenteN = torrente_surfaceNormal(torrenteWorld, torrenteGeo, torrenteV, torrenteDist,
                                torrente_vSky, torrenteFlat);
                        float torrenteCos = clamp(dot(-torrenteV, torrenteN), 0.0, 1.0);
                    #ifdef %3$s
                        // 0.3.0: the planar reflection at this pixel, bent by the ripples, near the mirror's plane.
                        if (torrente_Mirror.y > 0.5 && torrenteGeo.y > 0.5) {
                            float torrenteMw = (1.0 - smoothstep(0.15, 0.6, abs(torrenteRel.y - torrente_Mirror.x)))
                                    * torrente_mirrorFade(torrenteDist);
                            if (torrenteMw > 0.0) {
                                vec2 torrenteMuv = gl_FragCoord.xy * atmos_Screen.xy
                                        + (torrenteN.xz - torrenteGeo.xz) * (0.03 / (1.0 + torrenteDist * 0.02));
                                vec4 torrenteM = textureLod(torrente_MirrorTex, clamp(torrenteMuv, vec2(0.0), vec2(1.0)), 0.0);
                                torrente_reflect = vec4(torrenteM.rgb, torrenteM.a * torrenteMw * torrente_Mirror.z);
                            }
                        }
                    #endif

                        // 0.6.0: styles without the water texture's pattern do not read it (0.72: no change of light).
                        float torrenteLuma = 0.72;
                        if (torrente_Surface.w > 0.0 || torrente_Lod.y > 0.5) {
                            torrenteLuma = atmos_lum(texture(u_BlockTex, v_TexCoord, v_MaterialMipBias).rgb);
                        }
                #ifdef USE_VANILLA_COLOR_FORMAT
                        float torrenteShade = 1.0;
                #else
                        float torrenteShade = v_Color.a;
                #endif
                        vec3 torrenteLight = torrente_vLight * torrenteShade;
                        vec3 torrenteScatter = torrente_scatter(torrente_vTint, torrenteLight, torrenteLuma);

                        if (torrenteGeo.y < -0.5) {
                            diffuseColor = torrente_fromBelow(torrenteScatter, torrenteCos, torrenteDist);
                        } else {
                            // Water thickness along the view ray, from the opaque scene behind.
                            float torrenteThick = 3.0;
                            bool torrenteMeasured = false;
                            float torrenteZ = atmos_linearDepth(gl_FragCoord.z);
                #ifdef ATMOS_SCENE_DEPTH
                            if (atmos_Flags.x > 0.5 && torrente_Mode.x > 0.5) {
                                float torrenteZs = atmos_linearDepth(atmos_sceneDepth());
                                torrenteThick = max(torrenteZs - torrenteZ, 0.0) * torrenteDist / max(torrenteZ, 1e-3);
                                torrenteMeasured = true;
                            }
                #endif
                            bool torrenteComposite = false;
                            vec3 torrenteBehind = vec3(0.0);
                #if defined(%2$s) && defined(ATMOS_SCENE_COLOR) && defined(ATMOS_SCENE_DEPTH)
                            if (atmos_Flags.y > 0.5 && atmos_Flags.x > 0.5) {
                                vec2 torrenteUv = gl_FragCoord.xy * atmos_Screen.xy;
                                vec2 torrenteBend = (torrenteN.xz - torrenteGeo.xz) * (torrente_Waves.z * 0.02)
                                        * clamp(torrenteThick * 0.5, 0.0, 1.0) / (1.0 + torrenteDist * 0.05);
                                vec2 torrenteUvR = clamp(torrenteUv + torrenteBend, vec2(0.0), vec2(1.0));
                                float torrenteZr = atmos_linearDepth(textureLod(atmos_SceneDepth, torrenteUvR, 0.0).r);
                                if (torrenteZr < torrenteZ) {
                                    torrenteUvR = torrenteUv;
                                    torrenteZr = atmos_linearDepth(atmos_sceneDepth());
                                }
                                if (torrente_Mode.x > 0.5) {
                                    torrenteThick = max(torrenteZr - torrenteZ, 0.0) * torrenteDist / max(torrenteZ, 1e-3);
                                }
                                torrenteBehind = textureLod(atmos_SceneColor, torrenteUvR, 0.0).rgb;
                                // 0.8.0 (Celestial, water.color_split): red bends less and blue more, as with three
                                // indices of refraction; four more reads, only while it is on.
                                if (torrente_Cel.w > 0.0) {
                                    vec2 torrenteSplit = torrenteBend * (3.0 * torrente_Cel.w);
                                    // 0.10.0: only from what lies behind the water; a thing in front of it bled into it.
                                    vec2 torrenteUvRed = clamp(torrenteUvR - torrenteSplit, vec2(0.0), vec2(1.0));
                                    vec2 torrenteUvBlue = clamp(torrenteUvR + torrenteSplit, vec2(0.0), vec2(1.0));
                                    if (atmos_linearDepth(textureLod(atmos_SceneDepth, torrenteUvRed, 0.0).r) >= torrenteZ) {
                                        torrenteBehind.r = textureLod(atmos_SceneColor, torrenteUvRed, 0.0).r;
                                    }
                                    if (atmos_linearDepth(textureLod(atmos_SceneDepth, torrenteUvBlue, 0.0).r) >= torrenteZ) {
                                        torrenteBehind.b = textureLod(atmos_SceneColor, torrenteUvBlue, 0.0).b;
                                    }
                                }
                                torrenteComposite = true;
                            }
                #endif
                            vec4 torrenteStraight;
                            vec3 torrentePremul;
                            vec3 torrenteKeep;
                            torrente_sunDue = true;
                            torrente_sunRel = torrenteRel;
                            torrente_sunGeo = torrenteGeo;
                            torrente_shadeTop(torrenteV, torrenteN, torrenteCos, torrenteWorld, torrente_vSky, torrenteScatter,
                                    torrenteLight, torrente_transmittance(torrenteThick), torrenteThick, torrenteMeasured,
                                    torrenteFlat, torrenteStraight, torrentePremul, torrenteKeep);
                            diffuseColor = torrenteComposite ? vec4(torrenteBehind * torrenteKeep + torrentePremul, 1.0)
                                    : torrenteStraight;
                            vec3 torrenteDebug;
                            if (torrente_debug(torrente_vTint, torrenteLight, torrenteLuma, torrenteThick, torrenteKeep,
                                    torrenteDebug)) {
                                diffuseColor = vec4(torrenteDebug, 1.0);
                            }
                        }
                    }
                """.formatted(surface, refractionMacro, mirrorMacro, ripplesMacro);
    }

    // ---- Voxy LOD host (AtmospheraLib compat.voxy) -----------------------------------------------------------------

    /** LOD_DECL: the swell in both stages, the surface shading in the fragment stage. */
    static final String LOD_DECL = """
            #ifndef TORRENTE_LOD_DECL
            #define TORRENTE_LOD_DECL
            """ + SWELL + """
            #ifdef VOXY_EXT_STAGE_FRAGMENT
            """ + com.solarbiscuit.atmosphera.lib.world.LodTerrain.GLSL_DECL + RIPPLE_HELPERS + SHADE + """
            #endif
            #endif
            """;

    /**
     * LOD water surface: the same {@link #SHADE} with Voxy's inputs. Thickness comes from Voxy's opaque LOD depth (or,
     * 0.5.6, without it, from the lib's LOD terrain field: water top minus terrain top along the view), the
     * tint from Voxy's Bathymetry ramp (Bathymetry's vertex tint on Xenon). With refraction on, the composited form goes
     * to Voxy's premultiplied blending (what lies behind is the LOD seabed, unbent: the bend is far below a pixel at
     * LOD distances); otherwise the straight colour, as on Xenon without refraction.
     */
    static String lodSurface(String surface, String refractionMacro) {
        return """
                    if (%1$s(atmos_MaterialBits) != 0u && torrente_Lod.x > 0.5) {
                        vec3 torrenteRel = f.relPos;
                        float torrenteDist = max(length(torrenteRel), 1e-3);
                        vec3 torrenteV = torrenteRel / torrenteDist;
                        vec3 torrenteGeo = f.geoNormal;
                        vec3 torrenteWorld = atmos_worldPos(torrenteRel);
                        bool torrenteFlat;
                        vec3 torrenteN = torrente_surfaceNormal(torrenteWorld, torrenteGeo, torrenteV, torrenteDist,
                                f.sky, torrenteFlat);
                        float torrenteCos = clamp(dot(-torrenteV, torrenteN), 0.0, 1.0);
                    #ifdef TORRENTE_LOD_MIRROR
                        // 0.6.0 (T-10): LODs are drawn before this frame's reflection, so LOD water reads the last one, at
                        // the place this point of the water had on the screen then.
                        if (torrente_Mirror.w > 0.5 && torrenteGeo.y > 0.5) {
                            vec4 torrenteThen = vec4(torrenteRel + torrente_MirrorThen.xyz, 1.0);
                            float torrenteMw = (1.0 - smoothstep(0.3, 1.2, abs(torrenteThen.y - torrente_MirrorThen.w)))
                                    * torrente_mirrorFade(torrenteDist);
                            torrenteThen.y = torrente_MirrorThen.w;
                            float torrenteCw = dot(torrente_MirrorRowW, torrenteThen);
                            if (torrenteMw > 0.0 && torrenteCw > 1e-3) {
                                vec2 torrenteMuv = vec2(dot(torrente_MirrorRowX, torrenteThen), dot(torrente_MirrorRowY, torrenteThen))
                                        / torrenteCw * 0.5 + 0.5;
                                vec2 torrenteIn = step(vec2(0.0), torrenteMuv) * step(torrenteMuv, vec2(1.0));
                                torrenteMuv += (torrenteN.xz - torrenteGeo.xz) * (0.03 / (1.0 + torrenteDist * 0.02));
                                vec4 torrenteM = textureLod(torrente_MirrorLod, clamp(torrenteMuv, vec2(0.0), vec2(1.0)), 0.0);
                                torrente_reflect = vec4(torrenteM.rgb, torrenteM.a * torrenteMw * torrente_Mirror.z
                                        * torrenteIn.x * torrenteIn.y);
                            }
                        }
                    #endif
                        vec3 torrenteScatter = torrente_scatter(f.bathyTint, f.light,
                                atmos_lum(f.albedo.rgb));
                        if (torrenteGeo.y < -0.5) {
                            f.colour = torrente_fromBelow(torrenteScatter, torrenteCos, torrenteDist);
                        } else {
                            float torrenteThick = 3.0;
                            bool torrenteMeasured = false;
                            // 0.8.0: NeoVoxy 1.46 draws no LOD seabed under LOD water where the loaded chunks hand over
                            // to the LODs ("water over nothing"; it composites that water onto the frame under vanilla's
                            // water). The depth copy holds the clear value there, which read as hundreds of blocks of
                            // water: opaque, flat water in a ring (and over all of a fresh world's LODs). More than 512
                            // blocks of view path behind the water is taken as nothing behind it: the terrain field below.
                            float torrenteBehind = f.sceneDepth - f.fragDepth;
                            if (f.sceneDepth > 0.0 && torrenteBehind < 512.0 && torrente_Mode.x > 0.5) {
                                torrenteThick = max(torrenteBehind, 0.0) * torrenteDist / max(f.fragDepth, 1e-3);
                                torrenteMeasured = true;
                            } else if (torrente_Mode.x > 0.5) {
                                // 0.5.6: no opaque LOD depth (refraction off): the lib's LOD terrain field (8-block
                                // cells, lib 0.12.1) gives the column's water depth. Coarse, so no shore foam from it.
                                vec2 torrenteCol = atmos_lodTerrainAt(torrenteRel.xz);
                                if (torrenteCol.x > -1e3 && torrenteCol.y > torrenteCol.x + 0.01) {
                                    torrenteThick = min((torrenteCol.y - torrenteCol.x) / max(abs(torrenteV.y), 0.05), 256.0);
                                }
                            }
                            vec4 torrenteStraight;
                            vec3 torrentePremul;
                            vec3 torrenteKeep;
                            torrente_shadeTop(torrenteV, torrenteN, torrenteCos, torrenteWorld, f.sky, torrenteScatter,
                                    f.light, torrente_transmittance(torrenteThick), torrenteThick, torrenteMeasured,
                                    torrenteFlat, torrenteStraight, torrentePremul, torrenteKeep);
                #if defined(%2$s)
                            f.colour = vec4(torrentePremul, 1.0);
                            f.keep = torrenteKeep;
                            f.premultiplied = true;
                #else
                            f.colour = torrenteStraight;
                #endif
                            vec3 torrenteDebug;
                            if (torrente_debug(f.bathyTint, f.light, atmos_lum(f.albedo.rgb),
                                    torrenteThick, torrenteKeep, torrenteDebug)) {
                                f.colour = vec4(torrenteDebug, 1.0);
                                f.keep = vec3(0.0);
                            }
                        }
                    }
                """.formatted(surface, refractionMacro);
    }

    /**
     * LOD waves: top faces of sloped water quads (Voxy keeps them one voxel wide with shared corners, so nothing
     * cracks). Faded out past twice the transition end, where 0.1 blocks is far below a pixel.
     *
     * <p>0.11.10: {@code VOXY_EXT_QUAD_FLUID_SHAPE} (8) is read as a fraction, not with {@code &}. Mesa's compiler for AMD cards (25.2.8
     * with LLVM 20.1) crashed, and the game with it, on any offset that hangs on that bit as an integer, in the version of the shader it
     * makes for face culling, unless Gale's sway was in the same program. Linking does not show it: {@code draw_check.py} draws.
     */
    static String lodWaves(String surface) {
        return """
                    if (%s(atmos_MaterialBits) != 0u && v.face == 1u && fract(float(v.quadFlags & 255u) * 0.0625) >= 0.5
                            && torrente_Lod.x > 0.5) {
                        float torrenteFade = 1.0 - smoothstep(atmos_Lod.y, atmos_Lod.y * 2.0, length(position));
                        if (torrenteFade > 0.0) {
                            position.y += torrente_swell(atmos_worldPos(position).xz).x * torrenteFade;
                        }
                    }
                """.formatted(surface);
    }
}
