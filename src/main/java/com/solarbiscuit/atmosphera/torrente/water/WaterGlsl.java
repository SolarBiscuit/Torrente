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
     * {@link #rippleTables()}, caustic cells rounded per cell. Speeds changed by under 0.05%.
     */
    private static final String SWELL = """
            #ifndef TORRENTE_SWELL_DECL
            #define TORRENTE_SWELL_DECL
            #ifndef ATMOS_HOUR_CYCLE
            #define ATMOS_HOUR_CYCLE 0.0017453293
            #endif
            vec3 torrente_swell(vec2 torrenteP) {
                const vec2 torrenteD1 = vec2(0.8, 0.6);
                const vec2 torrenteD2 = vec2(-0.36, 0.933);
                const vec2 torrenteD3 = vec2(0.95, -0.312);
                const vec3 torrenteK = vec3(0.55, 0.85, 1.6);
                // 0.2.0: amplitudes weighted by how far each direction runs downwind (torrente_Swell, per frame on
                // the CPU from the lib's wind axes, summing to the same height). Directions and phases never turn.
                vec3 torrenteA = vec3(0.5, 0.3, 0.2) * torrente_Swell.xyz;
                vec3 torrentePh = vec3(dot(torrenteP, torrenteD1), dot(torrenteP, torrenteD2), dot(torrenteP, torrenteD3))
                        * torrenteK - atmos_Time.y * (vec3(745.0, 974.0, 1490.0) * ATMOS_HOUR_CYCLE);
                vec3 torrenteC = torrenteA * torrenteK * cos(torrentePh);
                vec2 torrenteG = torrenteD1 * torrenteC.x + torrenteD2 * torrenteC.y + torrenteD3 * torrenteC.z;
                return vec3(dot(torrenteA, sin(torrentePh)), torrenteG) * torrente_Waves.x;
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

    /** 0.6.0: the caustics' Voronoi cells, for the opaque passes only (they were compiled into the water too). */
    private static final String CAUSTIC_HELPERS = """
            // Distance to the nearest edge between animated Voronoi cells (0 on an edge).
            // torrenteRate: time scale of the layer (1.4, 1.68); each cell's rate is rounded to whole cycles per hour.
            float torrente_cells(vec2 torrenteP, float torrenteRate) {
                vec2 torrenteI = floor(torrenteP);
                vec2 torrenteF = fract(torrenteP);
                float torrenteD1 = 8.0;
                float torrenteD2 = 8.0;
                for (int y = -1; y <= 1; y++) {
                    for (int x = -1; x <= 1; x++) {
                        vec2 torrenteG = vec2(x, y);
                        vec2 torrenteH = atmos_hash22(torrenteI + torrenteG);
                        vec2 torrenteW = floor(torrenteRate * (0.6 + 0.5 * torrenteH) * 572.957795 + 0.5) * ATMOS_HOUR_CYCLE;
                        vec2 torrenteO = 0.5 + 0.38 * sin(atmos_Time.y * torrenteW + 6.2831853 * torrenteH);
                        vec2 torrenteR = torrenteG + torrenteO - torrenteF;
                        float torrenteD = dot(torrenteR, torrenteR);
                        if (torrenteD < torrenteD1) {
                            torrenteD2 = torrenteD1;
                            torrenteD1 = torrenteD;
                        } else if (torrenteD < torrenteD2) {
                            torrenteD2 = torrenteD;
                        }
                    }
                }
                return sqrt(torrenteD2) - sqrt(torrenteD1);
            }
            // Caustic brightness at a surface point (one layer on LOW, two on HIGH).
            float torrente_causticAt(vec2 torrenteP) {
                // 0.7.0 (T-16): read from the caustic map (CausticMap: both layers drawn once a frame, the edges already
                // shaped) while it holds this frame's pattern; the cells per pixel below otherwise.
                if (torrente_CausticMap.x > 0.5) {
                    float torrenteM = texture(torrente_CausticTex, torrenteP * torrente_CausticMap.y).r;
                    if (torrente_Caustics.w > 1.5) {
                        torrenteM = 0.65 * torrenteM + 0.35 * texture(torrente_CausticTex,
                                (torrenteP * 1.37 + vec2(3.1, 1.7)) * torrente_CausticMap.y).g;
                    }
                    return torrenteM;
                }
                // 0.5.0: sharper edges for styles that ask for them (torrente_CausticTint.a; 1 = as before).
                float torrenteEdge = 1.0 / max(torrente_CausticTint.a, 0.25);
                float torrenteC = 1.0 - smoothstep(0.0, 0.16 * torrenteEdge, torrente_cells(torrenteP, 1.4));
                if (torrente_Caustics.w > 1.5) {
                    float torrenteC2 = 1.0 - smoothstep(0.0, 0.2 * torrenteEdge, torrente_cells(torrenteP * 1.37 + vec2(3.1, 1.7), 1.68));
                    torrenteC = 0.65 * torrenteC + 0.35 * torrenteC2;
                }
                return torrenteC;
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
                    if (torrente_Waves.x > 0.0) {
                        vec3 torrenteSw = torrente_swell(torrenteWorld.xz);
                        torrente_swellH = torrenteSw.x;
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
                    if (torrenteOct > torrenteCoarse && torrente_Surface.y > 0.0) {
                        vec2 torrenteS = torrenteSlope + torrenteG * torrenteNorm;
                        vec3 torrenteNc = normalize(vec3(-torrenteS.x, 1.0, -torrenteS.y)) * sign(torrenteGeo.y);
                        vec3 torrenteL = atmos_SunDir.y > -0.05 ? atmos_SunDir.xyz : -atmos_SunDir.xyz;
                        vec3 torrenteH = normalize(torrenteL - torrenteV);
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
                    torrenteSlope += torrenteG * torrenteNorm + torrente_contact;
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
            // Top surface: body (transmittance), Fresnel sky reflection, sun/moon glint and shore foam, in both forms.
            void torrente_shadeTop(vec3 torrenteV, vec3 torrenteN, float torrenteCos, vec3 torrenteWorld, float torrenteSky,
                                   vec3 torrenteScatter, vec3 torrenteLight, vec3 torrenteT, float torrenteThick,
                                   bool torrenteMeasured, bool torrenteFlat,
                                   out vec4 torrenteStraight, out vec3 torrentePremul, out vec3 torrenteKeep) {
                float torrenteRain = atmos_Time.w;
                // 0.5.0 (Lagoon): shallow water (high transmittance) takes the style's shallow colour, lit like the rest.
                if (torrente_Shallow.a > 0.0) {
                    float torrenteShallow = torrente_Shallow.a * dot(torrenteT, vec3(0.333));
                    vec3 torrenteRatio = clamp(torrente_Shallow.rgb / max(torrente_Color.rgb, vec3(0.03)), 0.0, 4.0);
                    torrenteScatter = mix(torrenteScatter, torrenteScatter * torrenteRatio, torrenteShallow);
                }
                vec3 torrenteRgb = torrenteScatter;
                float torrenteAlpha = mix(torrente_Color.a, 1.0, 1.0 - dot(torrenteT, vec3(0.333)));
                // Shallow water still shows a little of its own colour.
                vec3 torrenteTs = torrenteT * (1.0 - torrente_Color.a * 0.5);
                torrentePremul = torrenteScatter * (1.0 - torrenteTs);
                torrenteKeep = torrenteTs;

                // Fresnel (Schlick, F0 0.02) sky reflection; covered water reflects much less sky.
                vec3 torrenteR = reflect(torrenteV, torrenteN);
                // 0.3.0: where the planar reflection has data, the scene above the water instead of the sky.
                vec3 torrenteSkyCol = torrente_reflect.rgb;
                if (torrente_reflect.a < 0.999) {
                    // 0.2.5: the drawn sky (lib SkyView, from a sky mod such as Atmosphera), else the fog-to-sky blend.
                    #ifdef ATMOS_SKY_VIEW
                    vec3 torrenteOpen = atmos_skyView(torrenteR);
                    #else
                    vec3 torrenteOpen = mix(atmos_FogColor.rgb, atmos_SkyColor.rgb, smoothstep(0.0, 0.35, torrenteR.y));
                    #endif
                    torrenteOpen *= mix(0.12, 1.0, smoothstep(0.5, 0.95, torrenteSky));
                    torrenteSkyCol = mix(torrenteOpen, torrente_reflect.rgb, torrente_reflect.a);
                }
                float torrenteGraze = 1.0 - torrenteCos;
                float torrenteGraze2 = torrenteGraze * torrenteGraze;
                float torrenteF = (0.02 + 0.98 * torrenteGraze2 * torrenteGraze2 * torrenteGraze) * torrente_Surface.x;
                torrenteRgb = mix(torrenteRgb, torrenteSkyCol, torrenteF);
                torrenteAlpha = mix(torrenteAlpha, 1.0, torrenteF);
                torrentePremul = mix(torrentePremul, torrenteSkyCol, torrenteF);
                torrenteKeep *= 1.0 - torrenteF;

                float torrenteSunUp = atmos_SunDir.y;
                vec3 torrenteL = torrenteSunUp > -0.05 ? atmos_SunDir.xyz : -atmos_SunDir.xyz;
                float torrenteLi = torrenteSunUp > -0.05 ? smoothstep(-0.05, 0.12, torrenteSunUp)
                        : 0.12 * smoothstep(0.05, 0.2, -torrenteSunUp);
                // Open sky above and no rain: what the sun's light on the water needs.
                float torrenteOpenSky = smoothstep(0.85, 1.0, torrenteSky) * (1.0 - 0.85 * torrenteRain);
                // Sunset orange to white for the sun; a cool tint for the moon (the hue of Lumis's night sun colour,
                // SunModel 0.80/0.88/1.10 scaled to 1). 0.2.4: the moon glint was sunset orange. Both glints are 0
                // at the switch (sunUp = -0.05), so it never pops.
                vec3 torrenteSunCol = torrenteSunUp > -0.05
                        ? mix(vec3(1.0, 0.62, 0.35), vec3(1.0, 0.97, 0.9), smoothstep(0.0, 0.3, torrenteSunUp))
                        : vec3(0.73, 0.80, 1.0);

                // 0.6.0 (T-9): the sun itself in the mirror. The sky view holds no sun disc, so water showed none. Where the
                // reflected ray meets the drawn sun (lib atmos_sunMirror: its direction and size), bent by the same waves
                // as the rest of the reflection. Hidden by what the planar reflection shows in front of it, by rain
                // (0.6.3: the sky hides its sun then) and by shadow. Fresnel share times 12, capped: the sun is far brighter than the sky, so it still
                // shows where the water reflects little. Waves too fine for the distance spread it wider and dimmer.
                if (torrente_Lod.z > 0.0 && torrenteSunUp > -0.02) {
                    float torrenteFarW = length(torrenteWorld - atmos_CameraPos.xyz) * 0.03;
                    float torrenteMirror = atmos_sunMirror(torrenteR, torrente_Surface.z * 0.05 * torrenteFarW / (1.0 + torrenteFarW));
                    torrenteMirror *= min(torrenteF * 12.0, 1.0) * torrente_Lod.z * torrenteOpenSky * (1.0 - torrente_reflect.a)
                            * (1.0 - torrenteRain) * smoothstep(-0.02, 0.03, torrenteSunUp);
                    if (torrenteMirror > 0.002) {
                        torrenteMirror *= torrente_sunlit();
                        vec3 torrenteDisc = atmos_SunColor.w > 0.5
                                ? atmos_SunColor.rgb / max(max(atmos_SunColor.r, max(atmos_SunColor.g, atmos_SunColor.b)), 1e-3)
                                : torrenteSunCol;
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
                    vec3 torrenteH = normalize(torrenteL - torrenteV);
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

                // Crest glow (0.2.0): looking towards a low sun, light shines through the thin tops of the swell.
                // Forward lobe pow(V.L, 4) x crest height x grazing view, in the water colour.
                float torrenteToSun = max(dot(torrenteV, torrenteL), 0.0);
                if (torrente_Light.x > 0.0 && torrenteSunUp > -0.05 && torrenteToSun > 0.3 && torrenteFlat && torrente_Waves.x > 0.0) {
                    float torrenteHn = torrente_swellH / max(torrente_Waves.x, 1e-4);
                    float torrenteToSun2 = torrenteToSun * torrenteToSun;
                    float torrenteGlow = torrenteToSun2 * torrenteToSun2 * smoothstep(0.15, 0.85, torrenteHn) * (1.0 - torrenteCos)
                            * torrenteLi * torrente_Light.x * torrenteOpenSky;
                    if (torrenteGlow > 0.001) {
                        vec3 torrenteGlowCol = torrente_Color.rgb * torrenteSunCol * (1.6 * torrenteGlow * torrente_sunlit());
                        torrenteRgb += torrenteGlowCol;
                        torrentePremul += torrenteGlowCol;
                    }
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
            """ + SWELL + """
            """ + RIPPLE_HELPERS + SHADE + """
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
                        float torrenteK = atmos_SunDir.w * (1.0 - 0.7 * atmos_Time.w) * torrente_Caustics.x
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
                #ifdef ATMOS_SUN_SHADOW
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
                            vec3 torrenteC3 = vec3(torrente_causticAt(torrenteP));
                            if (torrente_Light.z > 0.5) {
                                // Dispersion (HIGH, optional): red and blue focus a little apart, more with depth.
                                vec2 torrenteSpread = torrenteLw.xz * (0.012 * torrenteDepth) * torrente_Caustics.y
                                        + vec2(0.004 * torrenteDepth);
                                torrenteC3.r = torrente_causticAt(torrenteP + torrenteSpread);
                                torrenteC3.b = torrente_causticAt(torrenteP - torrenteSpread);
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
                        vec3 torrenteGeo = normalize(cross(dFdx(torrenteRel), dFdy(torrenteRel)));
                        if (dot(torrenteGeo, torrenteV) > 0.0) torrenteGeo = -torrenteGeo;
                        vec3 torrenteWorld = atmos_worldPos(torrenteRel);
                    #ifdef ATMOS_COLUMN_FIELD
                        // 0.2.2: rain reaches the surface when nothing stands above it (the rain top of a water
                        // column is its surface; under a roof or a tree it is higher). 0.6.0: only where rings are drawn.
                        if (torrente_Light.y > 0.0 && torrenteDist < 40.0 && torrenteGeo.y > 0.5) {
                            float torrenteRainTop = atmos_rainTop(torrenteRel);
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
                            if (f.sceneDepth > 0.0 && torrente_Mode.x > 0.5) {
                                torrenteThick = max(f.sceneDepth - f.fragDepth, 0.0) * torrenteDist / max(f.fragDepth, 1e-3);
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
     */
    static String lodWaves(String surface) {
        return """
                    if (%s(atmos_MaterialBits) != 0u && v.face == 1u && (v.quadFlags & VOXY_EXT_QUAD_FLUID_SHAPE) != 0u
                            && torrente_Lod.x > 0.5) {
                        float torrenteFade = 1.0 - smoothstep(atmos_Lod.y, atmos_Lod.y * 2.0, length(position));
                        if (torrenteFade > 0.0) {
                            position.y += torrente_swell(atmos_worldPos(position).xz).x * torrenteFade;
                        }
                    }
                """.formatted(surface);
    }
}
