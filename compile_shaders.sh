#!/bin/bash
# Optional offline shader compilation: GLSL -> SPIR-V using glslangValidator.
# The runtime compiles shaders through shaderc, so these .spv files are only a
# local convenience/inspection artifact and are not required for normal builds.
set -e

if [ -n "${GLSLANG_VALIDATOR:-}" ]; then
    GLSLANG=$GLSLANG_VALIDATOR
elif [ -n "${VULKAN_SDK:-}" ] && [ -x "$VULKAN_SDK/bin/glslangValidator" ]; then
    GLSLANG=$VULKAN_SDK/bin/glslangValidator
else
    GLSLANG=$(command -v glslangValidator || true)
fi

if [ -z "$GLSLANG" ] || [ ! -x "$GLSLANG" ]; then
    echo "glslangValidator not found; set GLSLANG_VALIDATOR or VULKAN_SDK, or add it to PATH" >&2
    exit 1
fi

cd "$(dirname "$0")"
count=0
for src in $(find . -path '*/src/main/resources/shaders/*' \( -name '*.vert' -o -name '*.frag' -o -name '*.comp' \) -size +0c 2>/dev/null); do
    out="$src.spv"
    if [ ! -f "$out" ] || [ "$src" -nt "$out" ] || [ -n "$(find "$(dirname "$src")" -name '*.glsl' -newer "$out" 2>/dev/null)" ]; then
        "$GLSLANG" -V "$src" -o "$out"
        echo "compiled $src"
        count=$((count+1))
    fi
done
echo "done ($count recompiled)"
