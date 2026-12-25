# OpenBackrooms

**THE COMPLEX REMEMBERS.**

[![Unreal Engine](https://img.shields.io/badge/Unreal%20Engine-5.9-0E1128?logo=unrealengine&logoColor=white)](#)
[![C++](https://img.shields.io/badge/C%2B%2B-20-00599C?logo=cplusplus&logoColor=white)](#)
[![Platform](https://img.shields.io/badge/Platform-Linux-FCC624?logo=linux&logoColor=black)](#)
[![Status](https://img.shields.io/badge/Status-Early%20Development-orange)](#)
[![License](https://img.shields.io/badge/License-TBD-lightgrey)](#license)

An open-source, procedurally generated Backrooms exploration project built in **Unreal Engine 5.9** with C++.

OpenBackrooms recreates the liminal, uncanny atmosphere of Kane Pixels' Backrooms through deterministic infinite world generation, thick architectural walls, impossible hidden chambers, PBR surfaces, and flickering fluorescent lighting.

---

## Features

### Infinite Procedural World
- Deterministic, seeded generation that continues infinitely in every direction, including negative coordinates.
- 16 m chunks streamed around the player in a Minecraft-style loop, with a 5×5 chunk active neighbourhood and hysteresis-based unloading.
- Chunk construction is budgeted per frame to avoid traversal hitches.

### Kane Pixels-Inspired Architecture
- Seeded 8 m macro blocks assembled into recognizable Backrooms spaces:
  - Open pillar halls
  - Single-column halls
  - Four-room partitions
  - Two-room divisions
  - Corridor strips
  - Offset room layouts
- Deterministic doors, open archways, and fully open boundary sides that align seamlessly across independently streamed chunks.
- Wallpapered square columns in open halls.

### Real Walls and Impossible Spaces
- Solid, variable-thickness walls ranging from approximately 10 cm to 1.1 m.
- Proper door jambs, reveals, lintels, and undersides.
- Rare hollow monolith walls up to 2.9 m thick containing a large hidden room with columns, carpet, and ceiling, visible only through a tiny aperture:
  - Letterbox slit
  - Small square hatch
  - Tall narrow peephole
- Hidden rooms are fully enclosed and cannot be entered through normal openings.
- Corner ownership rules prevent perpendicular impossible walls from intersecting or leaking.

### Lighting and Materials
- Two-sided PBR materials for wallpaper, carpet, and ceiling, using original procedurally generated albedo, normal, and roughness textures.
- Kane Pixels-inspired surfaces: yellowed Victorian trailing-leaf wallpaper, damp loop-pile carpet, and aged 0.5 m acoustic drop-ceiling tiles with T-bar grid.
- World-space texturing with continuous UVs across chunk boundaries.
- Full ceiling substrate beneath every fluorescent panel, eliminating gaps around fixtures.
- 42 cm emissive fluorescent panels on a global 2 m grid.
- Pooled `URectLightComponent` lighting: 576 lights follow the 3×3 chunk neighbourhood around the player.
- Optional nearest-light dynamic shadows without virtual shadow map overflow.
- Warm fluorescent post-process grade matching the original prototype.

---

## Controls

| Input | Action |
| --- | --- |
| `W` / `A` / `S` / `D` | Move forward / left / backward / right |
| `Space` / `Left Ctrl` | Move up / down |
| Mouse | Look around |
| `Esc` | Release or recapture the mouse cursor |
| Left mouse button | Recapture the mouse while released |

Movement is free-fly and follows the camera's look direction; collision is not currently enabled.

---

## Requirements

- **Operating system:** Linux
- **Unreal Engine:** 5.9
- **Graphics:** Vulkan 1.3 / Shader Model 6-capable GPU and driver
- **Toolchain:** Unreal Engine C++ toolchain (bundled Clang toolchain is supported)
- **Optional:** Python 3 for content generation

The required Unreal plugins (`ProceduralMeshComponent`, `PythonScriptPlugin`, `EditorScriptingUtilities`) are bundled with the engine and enabled by the project file.

---

## Getting Started

### 1. Clone the repository

```bash
git clone https://github.com/krxoid/openbackrooms.git
cd openbackrooms
```

### 2. Configure environment variables

```bash
export UE_ROOT=/path/to/UnrealEngine
export PROJECT_DIR=/path/to/openbackrooms
```

### 3. Generate content assets (optional)

Pre-generated textures, materials, and the startup map are stored under `Content/`. The original PBR source textures live under `SourceArt/Textures/` and can be regenerated procedurally:

```bash
python3 "$PROJECT_DIR/Scripts/generate_textures.py"
```

This writes seamless 2048×2048 albedo, normal, and roughness PNG sets for wallpaper, carpet, ceiling, and the default fallback surface. To rebuild the Unreal assets from those sources:

```bash
"$UE_ROOT/Engine/Binaries/Linux/UnrealEditor-Cmd" \
  "$PROJECT_DIR/openbackrooms.uproject" \
  -run=pythonscript \
  -Script="$PROJECT_DIR/Scripts/build_content.py" \
  -unattended -AllowCommandletRendering -nosplash
```

`Scripts/build_content.py` generates:

- `/Game/Textures` — imported PBR texture sets
- `/Game/Materials` — two-sided PBR material instances and emissive panel material
- `/Game/Maps/Backrooms` — startup map

The procedural generator requires Python 3 with `numpy`, `Pillow`, and `pycairo`.

### 4. Build the C++ module

```bash
"$UE_ROOT/Engine/Build/BatchFiles/Linux/Build.sh" \
  OpenBackroomsEditor Linux Development \
  -Project="$PROJECT_DIR/openbackrooms.uproject" \
  -WaitMutex -NoHotReloadFromIDE
```

### 5. Run the game

```bash
"$UE_ROOT/Engine/Binaries/Linux/UnrealEditor" \
  "$PROJECT_DIR/openbackrooms.uproject" \
  -game -windowed -ResX=1600 -ResY=900 -nosplash
```

Replace `-windowed -ResX=1600 -ResY=900` with `-fullscreen` for fullscreen play. You can also open `openbackrooms.uproject` in Unreal Editor and launch in Play mode.

---

## Configuration

The following console variables can be changed in-game with the Unreal console (`~`):

| Variable | Default | Description |
| --- | --- | --- |
| `r.Backrooms.Shadows` | `1` | `0` disables panel shadows, `1` enables shadows on the nearest lights, `2` enables shadows on all active lights |
| `r.Backrooms.ShadowLightCount` | `8` | Number of nearest lights casting shadows when shadows mode is `1` |
| `r.Backrooms.LightScale` | `1.0` | Scales panel rect-light radiance |
| `r.Backrooms.LightRadius` | `800` | Light attenuation radius in centimetres |

Default project settings in `Config/DefaultEngine.ini`:

- Startup map: `/Game/Maps/Backrooms`
- Game mode: `/Script/OpenBackrooms.OpenBackroomsGameMode`
- Virtual shadow maps disabled in favour of per-light shadow maps
- Lumen dynamic global illumination and reflections enabled

---

## How It Works

### World Grid

| Unit | Size | Purpose |
| --- | --- | --- |
| Cell | 2 m | Wall grid and floor layout |
| Ceiling tile | 0.5 m | Ceiling and panel placement |
| Macro block | 8 m | Architectural archetype layout |
| Chunk | 16 m | Streaming, geometry, and light ownership |

### Deterministic Chunk Generation

Every architectural decision is derived from the global seed and global cell/macro coordinates. Chunks never depend on generation order, so shared boundaries remain identical even when chunks are loaded independently in any order.

Each chunk owns the wall grid lines from its starting coordinate through its last interior line; the remaining boundary lines belong to the next chunk. Geometry is emitted into separate sections for wallpaper, carpet, ceiling, and emissive panels.

### Quads and Winding

World-space planar UVs are calculated per face, and triangle winding is corrected against the explicit face normal so two-sided materials, lighting, and shadows behave consistently from both sides.

### Light Pooling

Rather than creating and destroying light components as chunks stream, the world maintains a fixed pool of 576 rect lights sized for the 3×3 active light neighbourhood. When the player enters a new chunk, pooled lights are repositioned to the new active panels.

---

## Project Structure

```text
openbackrooms/
├── Config/
│   ├── DefaultEditor.ini
│   ├── DefaultEngine.ini
│   ├── DefaultGame.ini
│   └── DefaultInput.ini
├── Content/                       # Imported Unreal textures, materials, and map
├── Scripts/
│   ├── build_content.py           # Unreal asset and map importer
│   └── generate_textures.py       # Original procedural PBR texture generator
├── SourceArt/
│   └── Textures/                  # Generated PBR source PNGs
├── Source/
│   ├── OpenBackrooms.Target.cs
│   ├── OpenBackrooms/
│   │   ├── OpenBackrooms.Build.cs
│   │   ├── OpenBackrooms.cpp
│   │   ├── OpenBackroomsGameMode.*
│   │   ├── OpenBackroomsPawn.*
│   │   ├── OpenBackroomsPlayerController.*
│   │   └── OpenBackroomsWorld.*
│   └── OpenBackroomsEditor.Target.cs
└── openbackrooms.uproject
```

---

## Technology

| Component | Technology |
| --- | --- |
| Engine | Unreal Engine 5.9 |
| Language | C++20 |
| Geometry | `UProceduralMeshComponent` |
| Lighting | `URectLightComponent` |
| Materials | Unreal PBR material assets |
| Platform | Linux |

The original Java/LWJGL/Vulkan prototype serves as the reference for camera behaviour, movement, lighting, and textures.

---

## Current Status

OpenBackrooms is in early development. The current build focuses on infinite world streaming, procedural architecture, architectural depth, impossible spaces, and lighting. Collision, audio, gameplay objectives, and packaging are not yet implemented.

---

## Contributing

Contributions, issue reports, and architectural ideas are welcome. Feel free to open an issue or submit a pull request.

---

## License

License to be determined.

---

## Acknowledgements

- Inspired by Kane Pixels' *The Backrooms*.
- Built with Unreal Engine 5.
