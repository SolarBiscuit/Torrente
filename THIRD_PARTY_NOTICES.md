# Third-party notices

Torrente is licensed under the GNU General Public License v3.0 only (see `LICENSE` and `NOTICE`). Parts of its GLSL
and styles are adapted from the MIT-licensed work below; the notices are kept as the MIT license requires. MIT is
compatible with GPL-3.0, and the MIT terms continue to apply to that material. No Complementary Shaders code is used: the "Atmosphera" style
(named "Unbound" before 0.5.0) is a look-alike built from standard techniques (Fresnel-Schlick, Beer-Lambert, sums of sines).
Torrente 0.5.0 removed the Glimmer style, so no Glimmer Shaders values remain; the "Lagoon" style that replaced it is
original. Torrente 0.8.0 rebuilt the "Celestial" style from scratch with original values, so no Aurora Fantasy values
remain (the 0.7.0 file and its notice are kept, not shipped, in the project's `LegacyCode/Torrente/0.7.0-celestial-aurora/`).

## "Very fast procedural ocean" by afl_ext (wave normal octaves)
The detail wave normals in `water/WaterGlsl.java` (`torrente_ripple`) follow the octave scheme of this shader, which
Glimmer's `lib/water/waveNormals.glsl` also uses: https://www.shadertoy.com/view/MdXyzX. Torrente computes the
slope analytically in one pass instead of by finite differences. Licensed MIT by its author (afl_ext, 2017).


