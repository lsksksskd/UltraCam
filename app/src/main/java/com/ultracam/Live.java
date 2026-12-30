package com.ultracam;

import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.view.View;

/** Mejora en tiempo real en la GPU (Android 13 o superior). Mismas fórmulas que Enhancer. */
final class Live {
    private static final String CODE =
            "uniform shader image;\n"
            + "uniform float2 size;\n"
            + "uniform float s;\n"
            + "uniform float r;\n"
            + "float3 at(float2 p) { return float3(image.eval(clamp(p, float2(0.5), size - 0.5)).rgb); }\n"
            + "float lum(float3 c) { return dot(c, float3(0.301, 0.586, 0.113)); }\n"
            + "float around(float2 p, float d) {\n"
            + "  return (lum(at(p + float2(d, 0.0))) + lum(at(p - float2(d, 0.0)))\n"
            + "        + lum(at(p + float2(0.0, d))) + lum(at(p - float2(0.0, d)))) * 0.25;\n"
            + "}\n"
            + "half4 main(float2 p) {\n"
            + "  float3 c = at(p);\n"
            + "  float l = lum(c);\n"
            + "  float detail = clamp(l - around(p, r), -0.12, 0.12);\n"
            + "  float clarity = clamp(l - around(p, r * 9.0), -0.2, 0.2);\n"
            + "  float n = clamp(l + s * (1.6 * detail + 0.5 * clarity), 0.0, 1.0);\n"
            + "  n += (n * n * (3.0 - 2.0 * n) - n) * 0.25 * s;\n"
            + "  c += n - l;\n"
            + "  c = float3(n) + (c - float3(n)) * (1.0 + 0.18 * s);\n"
            + "  return half4(half3(clamp(c, 0.0, 1.0)), 1.0);\n"
            + "}\n";

    static void apply(View target, int width, int height, float strength) {
        if (strength <= 0 || width == 0) {
            target.setRenderEffect(null);
            return;
        }
        RuntimeShader shader = new RuntimeShader(CODE);
        shader.setFloatUniform("size", width, height);
        shader.setFloatUniform("s", strength);
        shader.setFloatUniform("r", Math.max(1f, Math.min(width, height) / 1080f));
        target.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "image"));
    }
}
