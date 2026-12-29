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
slope analytically in one pass instead of by finite differences. Licensed MIT by its author:

```
MIT License

Copyright (c) 2017-2023 afl_ext

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```


