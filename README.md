# OpenBackrooms

\<p align="center">
&#x20; \<strong>THE COMPLEX REMEMBERS.\</strong>
\</p>

\<p align="center">
&#x20; An open-source, procedural Backrooms exploration project.
&#x20; \<br>
&#x20; Built with Java, LWJGL 3 and Vulkan.
\</p>

\<p align="center">
&#x20; \<img src="[https://img.shields.io/badge/STATUS-EARLY%20DEVELOPMENT-39ff14?style=for-the-badge&labelColor=080b08](https://img.shields.io/badge/STATUS-EARLY%20DEVELOPMENT-39ff14?style=for-the-badge\&labelColor=080b08)" />
&#x20; \<img src="[https://img.shields.io/badge/PLATFORM-LINUX-39ff14?style=for-the-badge&labelColor=080b08](https://img.shields.io/badge/PLATFORM-LINUX-39ff14?style=for-the-badge\&labelColor=080b08)" />
&#x20; \<img src="[https://img.shields.io/badge/RENDERER-VULKAN-39ff14?style=for-the-badge&labelColor=080b08](https://img.shields.io/badge/RENDERER-VULKAN-39ff14?style=for-the-badge\&labelColor=080b08)" />
&#x20; \<img src="[https://img.shields.io/badge/LICENSE-TBD-39ff14?style=for-the-badge&labelColor=080b08](https://img.shields.io/badge/LICENSE-TBD-39ff14?style=for-the-badge\&labelColor=080b08)" />
\</p>

---

## What is OpenBackrooms?



OpenBackrooms is an open-source attempt at building a procedural Backrooms experience, with a focus on atmospheric environments, high-fidelity rendering and multi-platform support.

The project is being developed from the ground up.

## Technology

| Component       | Technology |
| --------------- | ---------- |
| Language        | Java       |
| Graphics API    | Vulkan     |
| Bindings        | LWJGL 3    |
| Mathematics     | JOML       |
| Build system    | Gradle     |
| Target platform | Linux      |

## Rendering

The project targets hardware-accelerated ray tracing through Vulkan.

Current development hardware:

- AMD Radeon RX 7600
- RADV / Mesa Vulkan driver
- Vulkan API 1.4

## Development status

- [x] Java project initialized
- [x] LWJGL integration
- [x] GLFW window initialization
- [x] Vulkan loader initialization
- [x] Physical device enumeration
- [x] Ray-tracing extension detection
- [ ] Ray-tracing feature verification
- [ ] Vulkan logical device
- [ ] Swapchain and presentation
- [ ] Acceleration structures
- [ ] Ray-tracing pipeline
- [ ] Procedural environment generation
- [ ] Ready to Play

## Building

Requirements:

- Linux
- JDK 25
- Gradle wrapper
- Vulkan-capable GPU and driver

```bash
git clone https://github.com/krxoid/openbackrooms.git
cd openbackrooms
./gradlew clean run
```

## Project philosophy

OpenBackrooms aims to be:

- Open source.
- Procedurally generated.
- Built around real-time graphics technologies.
- Designed for atmospheric exploration.

---

\<p align="center">
&#x20; \<sub>Everything must go.\</sub>
\</p>
