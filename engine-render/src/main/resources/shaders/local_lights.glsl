// Shared authored-point-light diffuse lighting. The including shader must declare
// the std430 LocalLights buffer as `lights` and the common CameraUBO as `ubo`.

vec3 localLightDiffuse(vec3 wp, vec3 n) {
    vec3 sum = vec3(0.0);
    int cnt = int(lights.header.x);
    float t = ubo.camPos.w;
    for (int i = 0; i < cnt; i++) {
        vec4 pr = lights.data[2 * i];
        vec3 L = pr.xyz - wp;
        float d2 = dot(L, L);
        float r2 = pr.w * pr.w;
        if (d2 >= r2) continue;
        float x = d2 / r2;
        float att = (1.0 - x * x);
        att = att * att / (d2 + 1.0);
        vec4 ci = lights.data[2 * i + 1];
        float ph = dot(pr.xyz, vec3(12.9898, 78.233, 37.719));
        float flick = 1.0 + 0.12 * sin(t * 8.0 + ph) * sin(t * 3.1 + ph * 1.7);
        float ndl = max(dot(n, L * inversesqrt(d2 + 1e-6)), 0.0);
        sum += ci.rgb * ci.w * att * ndl * flick;
    }
    return sum;
}
