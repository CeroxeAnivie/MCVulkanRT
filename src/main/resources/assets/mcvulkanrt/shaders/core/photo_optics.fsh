#version 400
#moj_import <mcvulkanrt:display_color.glsl>
uniform sampler2D InSampler;
uniform sampler2D DepthSampler;
uniform sampler2D NativeSampler;
uniform sampler2D SceneSampler;
layout(std140) uniform PhotoOpticsFrame {
    vec4 Sensor;    // tan(horizontal/vertical half-FOV), reverse depth to inverse blocks (scale, bias)
    vec4 Iris;      // focus in inverse blocks (-1 auto), manual f-number, meter present, defocus scale
    vec4 Field;     // equidistant mapping, peripheral aperture squeeze, corner attenuation in stops, lateral color
    vec4 Scatter;   // diffuse and horizontal fractions, respective radii at 1080 lines
    vec4 Pupil;     // vertical stretch, edge feather, full-aperture field loss (stops), streak cooling
    vec4 Ghost;     // two signed image magnifications, reflected energy, full-open reflection radius
    vec4 Coating;   // lens transmission tint; .w selects the quarter-resolution reflection pass
};
in vec2 texCoord;
out vec4 fragColor;

float inverseDistance(vec2 uv) {
    float depth = texture(DepthSampler, uv).r;
    // Clear depth is sky at infinity, not a receiver on the finite far clipping plane.
    return depth > 0.0 ? depth * Sensor.z + Sensor.w : 0.0;
}

vec3 radiance(vec2 uv) { return srgb_to_linear(texture(InSampler, uv).rgb); }

vec2 sourceCoord(vec2 ndc, float fieldRadius) {
    if (Field.x == 0.0) return 0.5 + 0.5 * ndc;
    // The input already covers the widened frustum. Output radius is proportional to ray angle;
    // projecting that ray into the captured perspective keeps both diagonals inside the source.
    float cornerSlope = length(Sensor.xy);
    float scale = fieldRadius > 0.00001 ? tan(fieldRadius * atan(cornerSlope)) / (fieldRadius * cornerSlope)
                                       : atan(cornerSlope) / cornerSlope;
    return 0.5 + 0.5 * ndc * scale;
}

float effectiveFStop() {
    float fStop = Iris.y;
    if (Iris.z > 0.0) {
        float metered = texelFetch(NativeSampler, ivec2(0), 0).b;
        if (metered > 0.0) fStop = metered;
    }
    return max(fStop, 1.0);
}

vec3 apertureGather(vec2 uv, vec3 center, vec2 px, vec2 field, float fieldRadius, float fStop, float opening) {
    float invZ = inverseDistance(uv);
    float focus = Iris.x < 0.0 ? inverseDistance(vec2(0.5)) : Iris.x;
    // Thin-lens defocus is proportional to the difference in reciprocal object distances.
    float radius = min(0.019, Iris.w * abs(invZ - focus) / fStop) / px.y;
    if (radius < 0.45) return center;
    vec2 radial = length(field) > 0.00001 ? normalize(field) : vec2(1, 0);
    float squeeze = Field.y * smoothstep(0.10, 0.95, fieldRadius);
    if (Pupil.x != 1.0) radial = vec2(1, 0); // Cylindrical optics keep the long axis vertical everywhere.
    vec2 axisX = radial * (1.0 - 0.8 * squeeze) / Pupil.x;
    vec2 axisY = vec2(-radial.y, radial.x) * (1.0 + 0.5 * squeeze) * Pupil.x;
    vec3 sum = center;
    float weight = 1.0;
    // Equal-area disk samples. The off-axis pupil contracts radially and stretches tangentially:
    // the major axis rotates around the optical center instead of smearing the entire picture.
    vec2 dir = vec2(1, 0);
    const mat2 turn = mat2(-0.7373689, 0.6754903, -0.6754903, -0.7373689);
    for (int i = 0; i < 32; ++i) {
        float r = sqrt((float(i) + 0.5) / 32.0);
        vec2 disk = dir * r;
        dir = turn * dir;
        vec2 offset = axisX * disk.x + axisY * disk.y;
        vec2 at = uv + px * radius * offset;
        // A linear color fetch covers four texels. A nearest-depth test lets foreground color bleed
        // through the other three at silhouettes; reject the footprint if its depths don't agree.
        vec4 depths = textureGather(DepthSampler, at);
        vec4 error = abs(depths * Sensor.z + sign(depths) * Sensor.w - invZ);
        float difference = max(max(error.x, error.y), max(error.z, error.w));
        float tolerance = max(0.018, invZ * 0.14);
        float accepted = 1.0 - smoothstep(tolerance, 3.0 * tolerance, difference);
        // A stopped-down iris transmits the clear central region of the radially graded pupil.
        accepted *= 1.0 - Pupil.y * smoothstep(0.25, 1.0, r * opening);
        sum += radiance(at) * accepted;
        weight += accepted;
    }
    return mix(center, sum / weight, smoothstep(0.45, 1.15, radius));
}

vec3 brightPart(vec3 color) {
    return color * smoothstep(0.42, 0.93, dot(color, vec3(0.2126, 0.7152, 0.0722)));
}

float peak(vec3 color) { return max(color.r, max(color.g, color.b)); }

vec3 reflectedImage(float magnification, vec2 pixelAspect, float irisRadius) {
    vec2 ndc = (2.0 * texCoord - 1.0) / magnification;
    if (any(greaterThanEqual(abs(ndc), vec2(1)))) return vec3(0);
    vec2 uv = sourceCoord(ndc, length(ndc * Sensor.xy) / length(Sensor.xy));
    // A uniformly bright sky or wall is not a compact source. Reject broad bright regions before
    // pupil integration, rather than superimposing an inverted copy of the scene on the photograph.
    vec2 surround = .065 * pixelAspect;
    float surroundPeak = max(max(peak(texture(InSampler, uv + vec2(surround.x, 0)).rgb),
                                 peak(texture(InSampler, uv - vec2(surround.x, 0)).rgb)),
                             max(peak(texture(InSampler, uv + vec2(0, surround.y)).rgb),
                                 peak(texture(InSampler, uv - vec2(0, surround.y)).rgb)));
    vec2 radius = pixelAspect * irisRadius / abs(magnification) * vec2(1.0 / Pupil.x, Pupil.x);
    vec2 dir = vec2(1, 0);
    const mat2 turn = mat2(.707107, .707107, -.707107, .707107);
    vec3 energy = vec3(0);
    for (int i = 0; i < 9; ++i) {
        vec2 at = uv + (i == 0 ? vec2(0) : radius * dir);
        vec3 s = texture(InSampler, at).rgb;
        float p = peak(s);
        energy += srgb_to_linear(s) * smoothstep(.66, .92, p) * smoothstep(.08, .35, p - surroundPeak);
        if (i != 0) dir = turn * dir;
    }
    return energy / 9.0;
}

vec3 diffuseLight(vec2 uv, vec2 unit) {
    vec3 soft = vec3(0);
    for (int i = 0; i < 8; ++i) {
        float angle = (float(i) + 0.5) * 0.78539816;
        vec2 offset = vec2(cos(angle), sin(angle)) * unit * Scatter.z;
        soft += radiance(uv + offset * 0.42) * 0.08 + radiance(uv - offset) * 0.045;
    }
    return soft;
}

vec3 horizontalStreak(vec2 uv, vec2 unit) {
    vec3 streak = vec3(0);
    float weight = 0.0;
    for (int i = 0; i < 12; ++i) {
        float t = (float(i) + 0.5) / 12.0;
        vec2 offset = vec2(t * t * Scatter.w * unit.x, 0);
        float w = 1.0 - 0.72 * t;
        streak += (brightPart(radiance(uv + offset)) + brightPart(radiance(uv - offset))) * w;
        weight += 2.0 * w;
    }
    return streak / weight;
}

void main() {
    vec2 px = 1.0 / vec2(textureSize(InSampler, 0));
    if (Coating.w > 0.5) {
        vec2 aspect = vec2(px.x / px.y, 1.0);
        float opening = clamp(1.4 / effectiveFStop(), 0.0, 1.0);
        float radius = Ghost.w * mix(.32, 1.0, opening);
        vec3 first = reflectedImage(Ghost.x, aspect, radius) * Coating.rgb;
        vec3 second = reflectedImage(Ghost.y, aspect, .64 * radius) * Coating.brg;
        // Encode faint energy before writing UNORM8; otherwise small reflections disappear in the first few bins.
        fragColor = vec4(sqrt(Ghost.z * (first + .46 * second)), 1.0);
        return;
    }
    vec2 ndc = 2.0 * texCoord - 1.0;
    vec2 field = ndc * Sensor.xy;
    float fieldRadius = length(field) / length(Sensor.xy);
    vec2 uv = sourceCoord(ndc, fieldRadius);
    vec4 sampleColor = texture(InSampler, uv);
    if (Field.w > 0.0) {
        // Direction is in sensor/pixel space, not anisotropic UV space.
        vec2 offset = field / length(Sensor.xy) * fieldRadius * Field.w * px / (1080.0 * px.y);
        sampleColor.r = texture(InSampler, uv + offset).r;
        sampleColor.b = texture(InSampler, uv - offset).b;
    }
    vec3 color = srgb_to_linear(sampleColor.rgb);
    float fieldLoss = Field.z * fieldRadius * fieldRadius;
    if (Iris.w > 0.0) {
        float fStop = effectiveFStop();
        float opening = min(1.0, 1.4 / fStop);
        color = apertureGather(uv, color, px, field, fieldRadius, fStop, opening);
        fieldLoss += Pupil.z * opening * opening * smoothstep(0.40, 0.98, fieldRadius);
    }
    if (Scatter.y > 0.0) {
        vec2 unit = px / (1080.0 * px.y);
        vec3 highlight = brightPart(color);
        if (Scatter.x > 0.0) color = mix(color, diffuseLight(uv, unit), Scatter.x);
        vec3 tint = mix(vec3(1), vec3(0.24, 0.62, 1.0), Pupil.w);
        color = max(vec3(0), color + Scatter.y * tint * (horizontalStreak(uv, unit) - highlight));
    }
    color *= exp2(-fieldLoss);
    vec3 reflection = texture(SceneSampler, texCoord).rgb;
    color += reflection * reflection;
    fragColor = vec4(linear_to_srgb(color), sampleColor.a);
}
