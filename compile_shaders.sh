#!/bin/bash
# Offline shader compilation: GLSL -> SPIR-V using the Vulkan SDK glslangValidator.
# Run after editing any shader in game/src/main/resources/shaders or engine-render/src/main/resources/shaders.
# Output (.spv) is written next to the source and packaged into the jar; the runtime
# loads .spv directly and only falls back to runtime shaderc compilation if missing.
set -e
GLSLANG=/var/home/maxime/Apps/vulkan-1.4.363.1/x86_64/bin/glslangValidator
[ -x "$GLSLANG" ] || GLSLANG=$(command -v glslangValidator) || { echo "glslangValidator not found"; exit 1; }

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
