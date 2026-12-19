vec2 minecraft_compute_light(vec3 lightDir0, vec3 lightDir1, vec3 normal) {
    // «Хамелеон» (honoka, Arena.light): особый свет мира — затенять как блоки: верх 1, север и юг 0,8, запад и восток 0,6,
    // низ 0,5, повёрнутая грань — между ними (ArenaShade 1.8.9). minecraft_mix_light_separate даёт min(1, x*0,6 + 0,4).
    if (lightDir0.y < -1.5) {
        vec3 q = normal * normal;
        float f = q.x * 0.6 + q.z * 0.8 + q.y * (normal.y > 0.0 ? 1.0 : 0.5);
        return vec2((f - 0.4) / 0.6, 0.0);
    }
    return vec2(dot(lightDir0, normal), dot(lightDir1, normal));
}
