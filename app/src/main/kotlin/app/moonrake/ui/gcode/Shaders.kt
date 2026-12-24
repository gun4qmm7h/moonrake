package app.moonrake.ui.gcode

/** The programs for the graphics chip, in GLSL ES 3.00. Lengths are in millimetres. */
internal object Shaders {
    /**
     * A printed line is a box with six triangles: of its six sides only three can face the eye, so only those are drawn.
     * Each box is one instance. It gets the two corners of the path that it lies between, see [Corners].
     */
    const val LINE_VERTEX = """#version 300 es
precision highp float;
precision highp int;

// Which end, side and height: 1 is the one closer to the eye, -1 the other.
layout(location = 0) in vec3 aCorner;
layout(location = 1) in vec3 aFrom;
layout(location = 2) in vec4 aFromData;
layout(location = 3) in vec3 aTo;
layout(location = 4) in vec4 aToData;

uniform mat4 uView;
uniform vec3 uEye;
uniform vec3 uLight;
uniform vec3 uColor;
uniform vec3 uLeftOut;
// Number of the first move that is drawn.
uniform int uFirst;
// The move that is only partly done, and how much of it.
uniform int uTip;
uniform float uTipPart;
// The last move that is done. Used when drawing what is still to come.
uniform int uDone;
uniform bool uToCome;
// For each object the last move that was printed before it was left out.
uniform ivec4 uLast[64];

flat out mediump vec4 vShade;
out mediump vec2 vAt;

void main() {
    int move = uFirst + gl_InstanceID;
    int part = int(aToData.w + 0.5);
    int last = uLast[part >> 2][part & 3];
    bool done = move <= last && (!uToCome || move <= uDone);
    if (aToData.y < 0.5 || aToData.y > 254.5 || done == uToCome) {
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
        vShade = vec4(0.0);
        vAt = vec2(0.0);
        return;
    }
    vec3 to = move == uTip ? mix(aFrom, aTo, uTipPart) : aTo;
    float joint = move == uTip ? 255.0 : aToData.x;
    vec2 along = aTo.xy - aFrom.xy;
    float len = length(along);
    along = len > 1e-5 ? along / len : vec2(1.0, 0.0);
    vec2 aside = vec2(-along.y, along.x);
    float wide = aToData.y * 0.005;
    float high = aToData.z * 0.01;

    // The faces that look at the eye
    float end = dot(along, uEye.xy - to.xy) > 0.0 ? 1.0 : -1.0;
    float side = dot(aside, uEye.xy - to.xy) > 0.0 ? 1.0 : -1.0;
    float up = uEye.z > to.z ? 1.0 : -1.0;

    bool atEnd = aCorner.x * end > 0.0;
    vec3 p = atEnd ? to : aFrom;
    float cut = atEnd ? joint : aFromData.x;
    vec2 out2;
    if (cut < 254.5) {
        // Both boxes that meet here are cut along the line that halves the angle between them.
        float a = cut * 0.012319971;
        vec2 m = vec2(cos(a), sin(a));
        out2 = m * (wide / dot(m, aside));
    } else {
        out2 = aside * wide;
        // The end of a line is round. Half of that is a fair length for a square one.
        p.xy += along * (atEnd ? 0.5 : -0.5) * wide;
    }
    p.xy += out2 * side * aCorner.y;
    if (aCorner.z * up < 0.0) p.z -= high;
    gl_Position = uView * vec4(p, 1.0);

    // The last corner of a triangle decides about its color: 2 for the top, 4 for the side, 6 for the end.
    vec3 color = last < 0x7fffffff ? uLeftOut : uColor;
    vec3 normal = gl_VertexID == 2 ? vec3(0.0, 0.0, up) : gl_VertexID == 4 ? vec3(aside * side, 0.0) : vec3(along * end, 0.0);
    float light = gl_VertexID == 2 ? 0.80 : 0.56 + 0.44 * max(dot(normal, uLight), 0.0);
    vShade = vec4(color * light, gl_VertexID == 2 ? 0.0 : 1.0);
    vAt = vec2(aCorner.y, aCorner.z * up * 0.5 + 0.5);
}
"""

    const val LINE_FRAGMENT = """#version 300 es
precision mediump float;
flat in mediump vec4 vShade;
in mediump vec2 vAt;
uniform float uStrength;
out vec4 color;

void main() {
    // Distance from the middle of the face, 1 at the edge. The edges are darker, so that lines and layers can be told apart.
    float at = vShade.a < 0.5 ? abs(vAt.x) : abs(vAt.y * 2.0 - 1.0);
    float pixel = fwidth(at);
    float edge = smoothstep(0.62 - pixel, 1.0, at);
    // Seen from far away, all edges would run together.
    edge *= clamp(1.35 - pixel * 1.5, 0.0, 1.0);
    color = vec4(vShade.rgb * (1.0 - 0.42 * edge), 1.0) * uStrength;
}
"""

    /** The bed, with a line every 10 mm. */
    const val BED_VERTEX = """#version 300 es
precision highp float;
uniform mat4 uView;
uniform vec4 uBed;
out highp vec2 vAt;
void main() {
    vec2 at = vec2((gl_VertexID & 1) == 0 ? uBed.x : uBed.z, (gl_VertexID & 2) == 0 ? uBed.y : uBed.w);
    // A little more, so that the outline is not cut in half.
    vec2 p = at + vec2((gl_VertexID & 1) == 0 ? -2.0 : 2.0, (gl_VertexID & 2) == 0 ? -2.0 : 2.0);
    vAt = p;
    gl_Position = uView * vec4(p, 0.0, 1.0);
}
"""

    const val BED_FRAGMENT = """#version 300 es
precision highp float;
in highp vec2 vAt;
uniform vec4 uBed;
uniform vec3 uColor;
out vec4 color;

// How much of this pixel is covered by lines that are [gap] apart. Lines that would run together fade.
float lines(vec2 at, vec2 pixel, float gap) {
    vec2 off = abs(at - gap * round(at / gap)) / pixel;
    vec2 cover = clamp(1.0 - off, 0.0, 1.0) * clamp(gap / pixel / 5.0 - 0.6, 0.0, 1.0);
    return max(cover.x, cover.y);
}

void main() {
    vec2 pixel = max(fwidth(vAt), vec2(1e-5));
    vec2 low = (vAt - uBed.xy) / pixel;
    vec2 high = (uBed.zw - vAt) / pixel;
    vec2 near = min(low, high);
    float inside = clamp(min(near.x, near.y) + 1.0, 0.0, 1.0);
    float rim = inside * clamp(1.6 - min(near.x, near.y), 0.0, 1.0);
    float all = max(max(0.45 * lines(vAt, pixel, 10.0), lines(vAt, pixel, 50.0)) * inside, rim);
    color = vec4(uColor, 1.0) * all;
}
"""

    const val NOZZLE_VERTEX = """#version 300 es
precision highp float;
layout(location = 0) in vec3 aPoint;
layout(location = 1) in vec3 aNormal;
uniform mat4 uView;
uniform vec3 uAt;
uniform float uSize;
uniform vec3 uLight;
uniform vec3 uColor;
out mediump vec3 vShade;
void main() {
    gl_Position = uView * vec4(uAt + aPoint * uSize, 1.0);
    float light = dot(aNormal, uLight);
    vShade = uColor * (0.62 + 0.38 * light) + vec3(0.22) * pow(max(light, 0.0), 6.0);
}
"""

    const val NOZZLE_FRAGMENT = """#version 300 es
precision mediump float;
in mediump vec3 vShade;
out vec4 color;
void main() { color = vec4(vShade, 1.0); }
"""

    val all: List<Triple<String, String, String>> = listOf(
        Triple("line", LINE_VERTEX, LINE_FRAGMENT), Triple("bed", BED_VERTEX, BED_FRAGMENT), Triple("nozzle", NOZZLE_VERTEX, NOZZLE_FRAGMENT),
    )
}
