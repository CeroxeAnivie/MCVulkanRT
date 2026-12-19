layout(std140) uniform SensorFrame {
    vec4 Camera; // exposure mode, requested f-number, seconds, ISO / 100
    vec4 Timing; // frame interval, reset history, metering pattern, exposure compensation in stops
    vec4 Style;  // grade, recording medium, adaptation rate (meter) or cadence (recording), integrate shutter
};
vec3 toLight(vec3 c) { return mix(c/12.92, pow((c+.055)/1.055,vec3(2.4)), greaterThan(c,vec3(.04045))); }
vec3 toDisplay(vec3 c) { return mix(12.92*c, 1.055*pow(max(c,vec3(0)),vec3(1./2.4))-.055, greaterThan(c,vec3(.0031308))); }
