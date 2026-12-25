// RT's normal is in world space and distance is measured along the camera ray.
// Reverse raster depth on that plane is affine in NDC xy.
vec4 opticalReceiverPlane(sampler2D distances, ivec2 pixel) {
    ivec2 extent = textureSize(distances, 0);
#ifdef INLINE_RECEIVER_PLANE
    if (any(lessThan(pixel, ivec2(0))) || any(greaterThanEqual(pixel, extent))) return vec4(0.0);
#endif
    vec4 hit = texelFetch(distances, pixel, 0);
    if (!(hit.w > 0.0) || any(isnan(hit)) || any(isinf(hit))) return vec4(0.0);
    vec2 ndc = (vec2(pixel) + .5) / vec2(extent) * vec2(2.0, -2.0) + vec2(-1.0, 1.0);
    vec4 nearPoint = ViewFromClip * vec4(ndc, 1.0, 1.0);
    vec3 point = normalize(nearPoint.xyz / nearPoint.w) * hit.w;
    vec3 normal = mat3(ViewRotation) * hit.xyz;
#ifdef RASTER_PLANE_GUIDE
    // NORMAL_DISTANCE contains a shading normal, not the slope of mapped
    // terrain. Test the raster face at its own centre against the RT hit;
    // using the coarse centre here would reject slanted or grazing planes.
    ivec2 raster = textureSize(DepthSampler,0);
    if(any(notEqual(raster,extent))){
        ivec2 dst=clamp(ivec2((ndc*.5+.5)*vec2(raster)),ivec2(0),raster-1);
        vec4 receiver=texelFetch(ReceiverMotionSampler,dst,0);
        vec2 packet=receiver.rg;
        vec3 axis=receiverSheet(packet);
        if(mappedReceiver(receiver) && staticReceiver(packet) && dot(axis,axis)>.5 && abs(dot(axis,hit.xyz))<.9999999){
            vec3 face=mat3(ViewRotation)*axis;
            vec4 candidate=vec4(face,-dot(face,point))*ViewFromClip;
            vec2 centre=(vec2(dst)+.5)*2./vec2(raster)-1.;
            float z=texelFetch(DepthSampler,dst,0).r;
            float residual=abs(dot(candidate,vec4(centre,z,1.)));
            float tolerance=abs(candidate.z)*max(1.e-8,z*2.e-4)+dot(abs(candidate.xy),2./vec2(raster))/128.;
            if(z>0. && abs(candidate.z)>1.e-6 && residual<=tolerance)normal=face;
        }
    }
#endif
    vec4 plane = vec4(normal, -dot(normal, point)) * ViewFromClip;
    if (abs(plane.z) < 1e-6) return vec4(0.0);
    vec3 depthPlane = -plane.xyw / plane.z;
    float depth = dot(depthPlane, vec3(ndc, 1.0));
    return depth > 0.0 && depth <= 1.0 ? vec4(depthPlane, depth) : vec4(0.0);
}
