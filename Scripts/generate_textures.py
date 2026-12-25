#!/usr/bin/env python3
"""Generates the original Kane Pixels-style Backrooms PBR texture sets.

All maps are authored from scratch (no external image assets) and written as
seamless 2048x2048 PNGs under SourceArt/Textures:

  wallpaper/  yellowed Victorian trailing-leaf wallpaper, 2 m x 2 m, four
              paper drops with subtle seams, damp patina and embossed ink.
  carpet/     damp golden-olive loop-pile broadloom carpet, 2 m x 2 m, with
              mottled moisture patches and matted pile.
  ceiling/    2 m x 2 m suspended acoustic ceiling, split into 4 x 4 half
              metre mineral-fibre tiles with T-bar grid, fissures and pinholes.
  default/    neutral warm painted plaster (fallback surface).

Outputs for each set: albedo_final.png, normal_final.png, roughness_final.png.

Run from the project root:
    python3 Scripts/generate_textures.py
"""

import math
import os
from pathlib import Path

import cairo
import numpy as np
from PIL import Image, ImageDraw


PROJECT_DIR = Path(__file__).resolve().parent.parent
OUTPUT_DIR = PROJECT_DIR / "SourceArt" / "Textures"
N = 2048
SEED = 0x0B4C4B52  # "BKRB"


# ---------------------------------------------------------------------------
# Small numeric helpers
# ---------------------------------------------------------------------------

def smoothstep(edge0, edge1, x):
    t = np.clip((x - edge0) / (edge1 - edge0), 0.0, 1.0)
    return (t * t * (3.0 - 2.0 * t)).astype(np.float32)


def normalize01(a, lo=1.0, hi=99.0):
    a = np.asarray(a, dtype=np.float32)
    p0, p1 = np.percentile(a, [lo, hi])
    if p1 - p0 < 1e-8:
        return np.zeros_like(a)
    return np.clip((a - p0) / (p1 - p0), 0.0, 1.0)


def gaussian_blur_periodic(arr, sigma):
    """Gaussian blur using an FFT, wrapping at the tile edges."""
    if sigma <= 0.0:
        return np.asarray(arr, dtype=np.float32)
    a = np.asarray(arr, dtype=np.float32)
    h, w = a.shape
    fy = np.fft.fftfreq(h)[:, None]
    fx = np.fft.rfftfreq(w)[None, :]
    kernel = np.exp(-2.0 * (np.pi * sigma) ** 2 * (fy * fy + fx * fx))
    return np.fft.irfft2(np.fft.rfft2(a) * kernel, s=(h, w)).astype(np.float32)


def band_noise(n, rng, k_low, k_high, beta=0.0, aniso=(1.0, 1.0), mode="band"):
    """Periodic band-limited fractal noise. k is cycles per n-pixel tile."""
    white = rng.standard_normal((n, n), dtype=np.float32)
    spec = np.fft.rfft2(white)
    ky = np.fft.fftfreq(n, d=1.0 / n)[:, None]
    kx = np.fft.rfftfreq(n, d=1.0 / n)[None, :]
    k = np.sqrt((kx * aniso[0]) ** 2 + (ky * aniso[1]) ** 2)
    k = np.maximum(k, 1e-6)
    if mode == "lowpass":
        filt = np.exp(-(k / k_high) ** 2)
    else:
        lo = 1.0 / (1.0 + (k_low / k) ** 8)
        hi = np.exp(-(k / k_high) ** 2)
        filt = lo * hi
    if beta:
        filt = filt * (k ** (-beta))
    filt[0, 0] = 0.0
    out = np.fft.irfft2(spec * filt, s=(n, n)).astype(np.float32)
    out -= out.mean()
    std = float(out.std())
    if std > 1e-8:
        out /= std
    return out


def height_to_normal(height, strength):
    """DirectX/UE tangent-space normal map from a periodic height field.

    Image rows increase down the texture (V direction). For a raised bump the
    normal tilts left on its left flank and up (negative green) on its top
    flank, which is the DirectX green convention Unreal expects.
    """
    h = height.astype(np.float32)
    dhdx = (np.roll(h, -1, axis=1) - np.roll(h, 1, axis=1)) * 0.5
    dhdy = (np.roll(h, -1, axis=0) - np.roll(h, 1, axis=0)) * 0.5
    nx = -dhdx * strength
    ny = -dhdy * strength
    nz = np.ones_like(nx)
    inv_len = 1.0 / np.sqrt(nx * nx + ny * ny + nz * nz)
    return np.stack((nx * inv_len, ny * inv_len, nz * inv_len), axis=-1)


def save_albedo(path, rgb):
    arr = np.clip(rgb, 0.0, 1.0)
    Image.fromarray((arr * 255.0 + 0.5).astype(np.uint8), "RGB").save(
        path, optimize=True)
    return arr


def save_normal(path, normal):
    n = np.clip(normal, -1.0, 1.0)
    encoded = n * 0.5 + 0.5
    # Keep blue strictly above 0.5; the z component is already positive.
    encoded[..., 2] = np.clip(encoded[..., 2], 0.5, 1.0)
    Image.fromarray((encoded * 255.0 + 0.5).astype(np.uint8), "RGB").save(
        path, optimize=True)
    xy_rms = float(np.sqrt(np.mean(n[..., 0] ** 2 + n[..., 1] ** 2)))
    return xy_rms


def save_roughness(path, rough):
    r = np.clip(rough, 0.0, 1.0)
    gray = (r * 255.0 + 0.5).astype(np.uint8)
    rgb = np.repeat(gray[..., None], 3, axis=2)
    Image.fromarray(rgb, "RGB").save(path, optimize=True)
    return r


def mix(a, b, t):
    t = np.asarray(t, dtype=np.float32)
    if t.ndim == 2:
        t = t[..., None]
    return a * (1.0 - t) + b * t


# ---------------------------------------------------------------------------
# Cairo mask canvases
# ---------------------------------------------------------------------------

class MaskCanvas:
    """Supersampled grayscale canvas for drawing vector ornament masks."""

    def __init__(self, size=N, ss=2):
        self.size = size
        self.ss = ss
        self.px = size * ss
        self.surface = cairo.ImageSurface(cairo.FORMAT_ARGB32, self.px, self.px)
        self.ctx = cairo.Context(self.surface)
        self.ctx.set_source_rgb(0, 0, 0)
        self.ctx.paint()
        self.ctx.scale(ss, ss)
        self.ctx.set_antialias(cairo.ANTIALIAS_BEST)
        self.ctx.set_line_cap(cairo.LINE_CAP_ROUND)
        self.ctx.set_line_join(cairo.LINE_JOIN_ROUND)

    def source(self, alpha=1.0):
        self.ctx.set_source_rgba(1.0, 1.0, 1.0, float(alpha))

    def get_mask(self):
        self.surface.flush()
        stride = self.surface.get_stride()
        raw = np.frombuffer(self.surface.get_data(), dtype=np.uint8)
        raw = raw.reshape(self.px, stride)[:, :self.px * 4].reshape(self.px, self.px, 4)
        gray = raw[:, :, 2].astype(np.float32) / 255.0  # R channel, black background
        if self.ss != 1:
            img = Image.fromarray((gray * 255.0 + 0.5).astype(np.uint8), "L")
            img = img.resize((self.size, self.size), Image.Resampling.LANCZOS)
            gray = np.asarray(img, dtype=np.float32) / 255.0
        return np.clip(gray, 0.0, 1.0)


def bezier_point(p0, p1, p2, p3, t):
    mt = 1.0 - t
    return (mt ** 3) * p0 + 3 * (mt ** 2) * t * p1 + 3 * mt * (t ** 2) * p2 + (t ** 3) * p3


def bezier_tangent(p0, p1, p2, p3, t):
    mt = 1.0 - t
    d = (3 * (mt ** 2) * (p1 - p0) + 6 * mt * t * (p2 - p1) + 3 * (t ** 2) * (p3 - p2))
    norm = math.hypot(float(d[0]), float(d[1]))
    if norm < 1e-6:
        return np.array([0.0, -1.0], dtype=np.float32)
    return d / norm


def add_leaf(ctx, L, W, curl=0.0):
    """Filled pointed leaf in local space, base at (0,0), tip near (L, curl)."""
    ctx.move_to(0.0, 0.0)
    ctx.curve_to(L * 0.20, -W, L * 0.68, -W * 0.92, L, curl)
    ctx.curve_to(L * 0.70, W * 0.66, L * 0.24, W * 0.78, 0.0, 0.0)
    ctx.close_path()
    ctx.fill()


def add_lobed_leaf(ctx, L, W, curl=0.0, lobes=2):
    """Victorian acanthus-style leaf: teardrop plus side lobes."""
    add_leaf(ctx, L, W, curl)
    for k in range(lobes):
        t = 0.28 + 0.26 * k
        if t >= 0.82:
            break
        side_len = L * (0.42 - 0.10 * k)
        side_w = W * 0.50
        for side in (-1.0, 1.0):
            ctx.save()
            ctx.translate(L * t, side * W * 0.10)
            ctx.rotate(side * (0.78 + 0.12 * k))
            add_leaf(ctx, side_len, side_w, curl * 0.35)
            ctx.restore()


def draw_sprig(dark_ctx, light_ctx, cx, cy, length, scale, rot,
               mirror, rng):
    """One trailing Victorian leaf sprig.

    The stem starts at the motif centre and climbs vertically; side leaves
    alternate along the stem, and thin veins are drawn into a separate light
    mask so the final print has subtle two-tone detail. Everything is drawn in
    the sprig's local space under one cairo transform so mirroring, rotation
    and scaling affect leaves, veins and stem consistently.
    """
    dark_ctx.save()
    if light_ctx is not None:
        light_ctx.save()
    for ctx in (dark_ctx, light_ctx):
        if ctx is None:
            continue
        ctx.translate(cx, cy)
        ctx.rotate(rot)
        ctx.scale(-scale if mirror else scale, scale)

    p0 = np.array([rng.uniform(-4, 4), 0.0], dtype=np.float32)
    p1 = np.array([rng.uniform(16, 34), -length * 0.34], dtype=np.float32)
    p2 = np.array([-rng.uniform(18, 38), -length * 0.70], dtype=np.float32)
    p3 = np.array([rng.uniform(-14, 16), -length], dtype=np.float32)
    ctrl = (p0, p1, p2, p3)

    # Stem.
    ctx = dark_ctx
    ctx.set_source_rgba(1, 1, 1, 0.95)
    ctx.set_line_width(2.6)
    ctx.move_to(float(p0[0]), float(p0[1]))
    ctx.curve_to(float(p1[0]), float(p1[1]),
                 float(p2[0]), float(p2[1]),
                 float(p3[0]), float(p3[1]))
    ctx.stroke()

    # Side leaves along the stem.
    leaf_count = 5 + int(rng.integers(0, 2))
    ts = np.linspace(0.18, 0.86, leaf_count) + rng.uniform(-0.025, 0.025, leaf_count)
    ts = np.clip(ts, 0.10, 0.92)
    for idx, t in enumerate(ts):
        side = -1.0 if (idx % 2 == 0) else 1.0
        p = bezier_point(*ctrl, float(t))
        tangent = bezier_tangent(*ctrl, float(t))
        tangent_angle = math.atan2(float(tangent[1]), float(tangent[0]))
        # Sweep the leaf outwards and forward from the stem.
        out_angle = tangent_angle + side * rng.uniform(0.92, 1.22)
        leaf_len = length * (0.31 + 0.08 * math.sin(math.pi * t)) * rng.uniform(0.88, 1.08)
        leaf_w = leaf_len * rng.uniform(0.27, 0.34)
        curl = rng.uniform(-0.10, 0.12) * leaf_len

        ctx.save()
        ctx.translate(float(p[0]), float(p[1]))
        ctx.rotate(out_angle)
        add_lobed_leaf(ctx, leaf_len, leaf_w, curl, lobes=2)
        ctx.restore()

        # Vein highlight mask (thin line through the leaf).
        if light_ctx is not None and rng.random() < 0.9:
            lctx = light_ctx
            lctx.save()
            lctx.translate(float(p[0]), float(p[1]))
            lctx.rotate(out_angle)
            lctx.set_source_rgba(1, 1, 1, 0.70)
            lctx.set_line_width(1.25)
            lctx.move_to(leaf_len * 0.10, 0.0)
            lctx.curve_to(leaf_len * 0.34, -leaf_w * 0.20,
                          leaf_len * 0.60, -leaf_w * 0.12,
                          leaf_len * 0.88, curl * 0.8)
            lctx.stroke()
            lctx.restore()

    # Terminal leaf at the stem tip.
    tip = bezier_point(*ctrl, 1.0)
    tangent = bezier_tangent(*ctrl, 1.0)
    tip_angle = math.atan2(float(tangent[1]), float(tangent[0]))
    tip_len = length * rng.uniform(0.25, 0.30)
    tip_w = tip_len * 0.31
    ctx.save()
    ctx.translate(float(tip[0]), float(tip[1]))
    ctx.rotate(tip_angle)
    add_lobed_leaf(ctx, tip_len, tip_w,
                   rng.uniform(-0.06, 0.08) * tip_len, lobes=2)
    ctx.restore()
    if light_ctx is not None:
        lctx = light_ctx
        lctx.save()
        lctx.translate(float(tip[0]), float(tip[1]))
        lctx.rotate(tip_angle)
        lctx.set_source_rgba(1, 1, 1, 0.65)
        lctx.set_line_width(1.2)
        lctx.move_to(tip_len * 0.10, 0.0)
        lctx.curve_to(tip_len * 0.36, -tip_w * 0.18,
                      tip_len * 0.62, -tip_w * 0.10,
                      tip_len * 0.88, 0.0)
        lctx.stroke()
        lctx.restore()

    # A few small berries / buds near the lower stem to enrich the repeat.
    for _k in range(int(rng.integers(2, 4))):
        t = rng.uniform(0.08, 0.36)
        p = bezier_point(*ctrl, float(t))
        side = rng.choice([-1.0, 1.0])
        tangent = bezier_tangent(*ctrl, float(t))
        n = np.array([-tangent[1], tangent[0]]) * side
        bp = p + n * rng.uniform(12, 22)
        ctx.set_source_rgba(1, 1, 1, 1.0)
        ctx.arc(float(bp[0]), float(bp[1]), rng.uniform(3.2, 5.0), 0, 2 * math.pi)
        ctx.fill()

    dark_ctx.restore()
    if light_ctx is not None:
        light_ctx.restore()


# ---------------------------------------------------------------------------
# Wallpaper
# ---------------------------------------------------------------------------

def build_wallpaper():
    print("Generating wallpaper ...")
    rng = np.random.default_rng(SEED + 1)

    # ----- vector ornament masks -----
    dark_canvas = MaskCanvas()
    dark_canvas.source()
    light_canvas = MaskCanvas()
    dark_ctx = dark_canvas.ctx
    light_ctx = light_canvas.ctx

    # Half-drop lattice of trailing foliage sprigs: 8 columns x 8 rows over the
    # 2 m tile (~25 cm spacing) with alternating mirrored/leaning sprigs.
    cols = 8
    rows = 8
    dx = N / cols
    dy = N / rows
    motif_rng = np.random.default_rng(SEED + 11)
    for row in range(rows):
        y = (row + 0.52) * dy
        x_offset = (dx * 0.5) if (row % 2) else 0.0
        for col in range(cols):
            x = (col + 0.5) * dx + x_offset
            # Periodic wrap: duplicate a motif if its sprig reaches an edge.
            mirror = ((col + row) % 2 == 1)
            lean = (0.20 if (row % 4 < 2) else -0.20) + motif_rng.uniform(-0.10, 0.10)
            length = motif_rng.uniform(188.0, 212.0)
            scale = motif_rng.uniform(0.94, 1.04)
            for ox in (-N, 0, N):
                for oy in (-N, 0, N):
                    sx = x + ox
                    sy = y + oy
                    if sx < -260 or sx > N + 260 or sy < -300 or sy > N + 300:
                        continue
                    draw_sprig(dark_ctx, light_ctx,
                               sx, sy, length, scale, lean, mirror,
                               np.random.default_rng(motif_rng.integers(0, 2**31)))

    # Small filler leaf/bud clusters at the cell corners of the half-drop grid.
    filler_rng = np.random.default_rng(SEED + 12)
    for row in range(rows + 1):
        y = row * dy + dy * 0.06
        for col in range(cols):
            x = (col + 0.5) * dx + (dx * 0.25 if row % 2 == 0 else -dx * 0.25)
            for ox in (-N, 0, N):
                for oy in (-N, 0, N):
                    sx, sy = x + ox, y + oy
                    if sx < -40 or sx > N + 40 or sy < -40 or sy > N + 40:
                        continue
                    dark_ctx.save()
                    dark_ctx.translate(sx, sy)
                    dark_ctx.rotate(filler_rng.uniform(-0.5, 0.5))
                    for k in range(3):
                        ang = -math.pi * 0.5 + (k - 1) * 0.85
                        dark_ctx.save()
                        dark_ctx.rotate(ang)
                        length = filler_rng.uniform(17.0, 25.0)
                        add_leaf(dark_ctx, length, length * 0.34, filler_rng.uniform(-2, 2))
                        dark_ctx.restore()
                    dark_ctx.arc(0, 0, 4.2, 0, 2 * math.pi)
                    dark_ctx.fill()
                    dark_ctx.restore()

    dark_mask = dark_canvas.get_mask()
    light_mask = light_canvas.get_mask()

    # Soften ink bleed slightly, like printed/embossed wallpaper.
    dark_soft = gaussian_blur_periodic(dark_mask, 0.35)
    light_soft = gaussian_blur_periodic(light_mask, 0.30)

    # ----- procedural surface fields -----
    broad = band_noise(N, rng, 1.2, 7.0, beta=1.0)          # large yellowing / patina
    medium = band_noise(N, rng, 8.0, 36.0, beta=0.8)        # mid mottling
    fine = band_noise(N, rng, 90.0, 520.0, beta=0.0)        # paper grain
    fiber = band_noise(N, rng, 24.0, 150.0, beta=0.5, aniso=(1.0, 0.42))
    stain_field = 0.68 * band_noise(N, rng, 1.0, 7.0, beta=1.2) + \
                  0.32 * band_noise(N, rng, 7.0, 22.0, beta=0.9)
    stain_field = (stain_field - stain_field.mean()) / stain_field.std()
    stain = smoothstep(0.45, 1.7, stain_field)              # damp brownish blotches

    # A faint water ring or two to break up the 2 m repeat without becoming a
    # recognisable landmark.
    ys, xs = np.mgrid[0:N, 0:N].astype(np.float32)
    ring = np.zeros((N, N), dtype=np.float32)
    for (cx, cy, r0, amp) in ((1320.0, 690.0, 150.0, 0.055),
                              (420.0, 1570.0, 96.0, 0.040)):
        for ox in (-N, 0, N):
            for oy in (-N, 0, N):
                dxx = xs - (cx + ox)
                dyy = ys - (cy + oy)
                rr = np.sqrt(dxx * dxx + dyy * dyy)
                wobble = 1.0 + 0.10 * np.sin(np.arctan2(dyy, dxx) * 5.0 + cx * 0.01)
                edge = np.exp(-((rr / wobble - r0) / 6.0) ** 2)
                inner = smoothstep(r0, r0 - 20.0, rr) * 0.35
                ring += amp * (edge + inner * 0.35)
    ring = np.clip(ring, 0.0, 0.12)

    # Vertical paper drops every 0.5 m (four drops across the 2 m tile).
    drop_px = N / 4.0
    drop_dist = np.abs(((xs + drop_px * 0.5) % drop_px) - drop_px * 0.5)
    seam_core = np.exp(-(drop_dist / 0.85) ** 2)
    seam_soft = np.exp(-(drop_dist / 5.5) ** 2)
    seam_shadow = np.exp(-((drop_dist - 2.2) / 1.4) ** 2)
    # Per-drop subtle tone difference.
    drop_idx = np.floor((xs + drop_px * 0.5) / drop_px).astype(np.int32) % 4
    drop_delta = np.array([0.008, -0.006, 0.004, -0.009], dtype=np.float32)
    drop_tint = drop_delta[drop_idx]

    # Faint vertical damp streaks along a few paper drops.
    rng_streak = np.random.default_rng(SEED + 13)
    streak = np.zeros((N, N), dtype=np.float32)
    for drop in range(4):
        center = drop * drop_px
        for k in range(2):
            sx = center + rng_streak.uniform(-70, 70)
            width = rng_streak.uniform(18, 55)
            phase = rng_streak.uniform(0, 6.28)
            dist = np.abs(((xs - sx + N * 0.5) % N) - N * 0.5)
            band = np.exp(-(dist / width) ** 2)
            mod = 0.5 + 0.5 * np.sin(ys / N * 2 * math.pi * rng_streak.integers(1, 3) + phase)
            streak += band * (0.35 + 0.65 * mod) * rng_streak.uniform(0.25, 0.5)
    streak = gaussian_blur_periodic(np.clip(streak, 0, 1), 8.0)

    # ----- albedo -----
    ground = np.array([0.795, 0.690, 0.360], dtype=np.float32)   # warm mustard yellow
    ground = ground[None, None, :] * (
        1.0 + 0.045 * broad[..., None] + 0.022 * medium[..., None]
        + drop_tint[..., None] + 0.012 * fiber[..., None])
    # Small overall hue drift: patina areas lean olive-brown, highlights creamier.
    patina = np.clip(0.5 + 0.5 * broad, 0, 1)[..., None]
    ground = mix(ground, ground * np.array([0.93, 0.90, 0.73], dtype=np.float32), patina * 0.55)

    # Damp stains and rings.
    stain_color = np.array([0.60, 0.515, 0.285], dtype=np.float32)
    ground = mix(ground, stain_color[None, None, :] * (1.0 + 0.05 * medium[..., None]),
                 stain * 0.30)
    ground = mix(ground, ground * np.array([0.80, 0.73, 0.55], dtype=np.float32),
                 np.clip(streak * 0.16, 0, 0.16))
    ground = mix(ground, ground * np.array([0.74, 0.66, 0.47], dtype=np.float32),
                 np.clip(ring * 2.4, 0, 0.20))

    # Printed ornament: deep olive-gold silhouette with soft variation and
    # lighter vein/highlight gold inside the leaves.
    motif_dark = np.array([0.610, 0.512, 0.238], dtype=np.float32)
    motif_dark = motif_dark[None, None, :] * (
        1.0 + 0.055 * medium[..., None] + 0.035 * broad[..., None])
    motif_light = np.array([0.865, 0.785, 0.480], dtype=np.float32)

    ink = np.clip(dark_soft * (0.97 + 0.05 * fine), 0.0, 1.0)
    rgb = ground * (1.0 - ink[..., None] * 0.90) + motif_dark * (ink[..., None] * 0.90)
    # Fine highlight veins only where the ornament exists.
    hl = np.clip(light_soft * purge_outside(dark_mask), 0.0, 1.0)
    rgb = mix(rgb, motif_light[None, None, :], hl * 0.42)

    # Paper-drop seams: soft grime, a narrow recessed shadow line and a tiny
    # lit lip on the lower edge.
    rgb = rgb * (1.0 - 0.055 * seam_soft[..., None])
    rgb = rgb * (1.0 - 0.17 * seam_core[..., None])
    rgb = rgb + 0.045 * seam_shadow[..., None] * np.array([1.0, 0.98, 0.88], dtype=np.float32)

    # Subtle edge scuffs / dirt speckle.
    speck = smoothstep(2.3, 3.3, band_noise(N, rng, 130.0, 600.0, beta=0.1))
    rgb = rgb * (1.0 - 0.14 * speck[..., None])

    # Paper grain shadowing.
    rgb = rgb * (1.0 + 0.018 * fine[..., None] + 0.010 * fiber[..., None])

    # ----- height & normal -----
    height = (
        0.055 * fine
        + 0.040 * fiber
        + 0.035 * medium
        + 0.050 * dark_soft
        + 0.018 * hl
        + 0.32 * gaussian_blur_periodic(seam_shadow - seam_core, 0.8)
        - 0.050 * gaussian_blur_periodic(seam_soft, 3.0)
        + 0.040 * gaussian_blur_periodic(broad, 4.0)
    )
    out_dir = OUTPUT_DIR / "wallpaper"
    out_dir.mkdir(parents=True, exist_ok=True)
    normal = height_to_normal(height, strength=3.2)
    xy_rms = save_normal(out_dir / "normal_final.png", normal)

    # ----- roughness -----
    rough = (
        0.665
        + 0.035 * medium
        + 0.020 * fine
        - 0.070 * ink
        - 0.035 * hl
        + 0.060 * stain
        + 0.035 * streak
        + 0.14 * seam_core
        - 0.045 * patina[..., 0]
        + 0.03 * ring * 2.0
    )
    rough = np.clip(rough, 0.34, 0.90)

    save_albedo(out_dir / "albedo_final.png", rgb)
    save_roughness(out_dir / "roughness_final.png", rough)
    print("  wallpaper: mean albedo sRGB =",
          tuple(int(v * 255) for v in rgb.reshape(-1, 3).mean(axis=0)),
          " rough mean/std = %.3f/%.3f" % (float(rough.mean()), float(rough.std())),
          " normal xy rms = %.3f" % xy_rms)


def purge_outside(dark_mask, threshold=0.06):
    """Suppress highlight veins floating outside the ornament silhouette."""
    support = smoothstep(0.0, threshold, dark_mask)
    return support


# ---------------------------------------------------------------------------
# Carpet
# ---------------------------------------------------------------------------

def worley_tufts(n, cells, rng):
    """Periodic jittered-grid Worley noise for loop-pile carpet tufts."""
    cell = n / float(cells)
    # Precomputed per-cell random tables wrapped modulo cells.
    jx = rng.uniform(0.16, 0.84, (cells, cells)).astype(np.float32)
    # Smaller jitter in Y gives a faint woven row rhythm.
    jy = rng.uniform(0.30, 0.70, (cells, cells)).astype(np.float32)
    t_tone = rng.random((cells, cells)).astype(np.float32)
    t_hue = rng.random((cells, cells)).astype(np.float32)
    t_tint = rng.random((cells, cells)).astype(np.float32)
    t_fleck = rng.random((cells, cells)).astype(np.float32)

    coordinates = np.arange(n, dtype=np.float32) / cell
    gx_line = np.floor(coordinates).astype(np.int32)
    # Broadcasted pixel cell coordinates and local coordinates.
    gx = gx_line[None, :]
    gy = gx_line[:, None]
    fx = coordinates[None, :]
    fy = coordinates[:, None]

    best_d = np.full((n, n), 1e9, dtype=np.float32)
    best_tone = np.zeros((n, n), dtype=np.float32)
    best_hue = np.zeros((n, n), dtype=np.float32)
    best_tint = np.zeros((n, n), dtype=np.float32)
    best_fleck = np.zeros((n, n), dtype=np.float32)

    for ny in (-1, 0, 1):
        for nx in (-1, 0, 1):
            cx = (gx + nx) % cells
            cy = (gy + ny) % cells
            px = (gx + nx) + jx[cy, cx]
            py = (gy + ny) + jy[cy, cx]
            ddx = fx - px
            ddy = fy - py
            d2 = ddx * ddx + ddy * ddy
            upd = d2 < best_d
            best_d = np.where(upd, d2, best_d)
            best_tone = np.where(upd, t_tone[cy, cx], best_tone)
            best_hue = np.where(upd, t_hue[cy, cx], best_hue)
            best_tint = np.where(upd, t_tint[cy, cx], best_tint)
            best_fleck = np.where(upd, t_fleck[cy, cx], best_fleck)

    f1 = np.sqrt(best_d).astype(np.float32)
    return f1, best_tone, best_hue, best_tint, best_fleck


def build_carpet():
    print("Generating carpet ...")
    rng = np.random.default_rng(SEED + 2)

    f1, tone, hue, tint, fleck = worley_tufts(N, 512, rng)
    # Individual loop bump, high at the centre of each tuft.
    bump = 1.0 - smoothstep(0.10, 0.82, f1)
    # Very small planar variation per tuft cell.
    loop_shade = 0.86 + 0.22 * tone + 0.06 * bump

    # ----- periodic fields -----
    broad = band_noise(N, rng, 1.0, 6.0, beta=1.1)
    medium = band_noise(N, rng, 7.0, 34.0, beta=0.8)
    puff = band_noise(N, rng, 10.0, 48.0, beta=0.7)
    fine = band_noise(N, rng, 140.0, 750.0, beta=0.0)
    fiber = band_noise(N, rng, 70.0, 420.0, beta=0.2, aniso=(0.65, 1.0))

    # Dampness field with irregular wet patches. Top third is visibly damp.
    # Soft, broad falloff and a gentle organic modulation avoid a hard "camo"
    # edge while keeping a few darker damp cores.
    damp_raw = 0.68 * band_noise(N, rng, 1.3, 7.0, beta=1.15) + \
               0.32 * band_noise(N, rng, 6.0, 19.0, beta=0.85)
    damp_raw = (damp_raw - damp_raw.mean()) / damp_raw.std()
    threshold = float(np.quantile(damp_raw, 0.68))
    damp = smoothstep(threshold - 0.30, threshold + 0.62, damp_raw)
    damp = damp * (0.86 + 0.14 * smoothstep(-1.0, 1.0, medium))
    tide = np.exp(-((damp_raw - threshold - 0.04) / 0.16) ** 2)
    core = smoothstep(threshold + 0.22, threshold + 1.05, damp_raw)

    # ----- dry tuft colour -----
    # Muted golden / olive-brown wool with per-tuft variation.
    dark_wool = np.array([0.455, 0.375, 0.205], dtype=np.float32)
    mid_wool = np.array([0.620, 0.520, 0.305], dtype=np.float32)
    light_wool = np.array([0.745, 0.650, 0.425], dtype=np.float32)

    hm = hue[..., None]
    dry = np.where(hm < 0.5,
                   dark_wool + (mid_wool - dark_wool) * (hm * 2.0),
                   mid_wool + (light_wool - mid_wool) * ((hm - 0.5) * 2.0))
    # Minor warm/olive cast variation.
    dry = dry * (0.94 + 0.12 * tint[..., None])
    dry = dry * (0.86 + 0.27 * tone[..., None])
    # Sparse pale fibre flecks.
    dry = dry + np.array([0.10, 0.09, 0.055], dtype=np.float32) * \
        smoothstep(0.93, 0.995, fleck)[..., None]
    # Darker gaps between tufts.
    dry = dry * (0.82 + 0.18 * bump[..., None])

    # Large-scale wear/mottle and micro fibre variation.
    dry = dry * (1.0 + 0.045 * broad[..., None] + 0.030 * medium[..., None]
                 + 0.018 * fine[..., None] + 0.012 * fiber[..., None])
    dry = dry * loop_shade[..., None].clip(0.84, 1.14)

    # ----- damp blending -----
    # Wet pile is browner and darker; keep the contrast plausible for slightly
    # damp broadloom rather than soaked patches.
    damp_color = dry * np.array([0.760, 0.725, 0.660], dtype=np.float32)
    damp_color = damp_color * (1.0 - 0.065 * core[..., None])
    dampled = mix(dry, damp_color, damp)
    # Faint tide/water-edge staining just outside wet patches.
    rgb = dampled * (1.0 - 0.050 * tide[..., None])
    # Overlay a subtle moisture mottle into the dry areas too.
    rgb = rgb * (1.0 - 0.028 * smoothstep(0.0, 1.0, medium)[..., None])

    # ----- height & normal -----
    height = (
        0.80 * bump * (1.0 - 0.12 * damp)
        + 0.075 * fine
        + 0.038 * fiber
        + 0.060 * puff
        + 0.050 * medium
        + 0.030 * broad
        - 0.075 * damp
        - 0.020 * tide
    )
    out_dir = OUTPUT_DIR / "carpet"
    out_dir.mkdir(parents=True, exist_ok=True)
    normal = height_to_normal(height, strength=1.25)
    xy_rms = save_normal(out_dir / "normal_final.png", normal)

    # ----- roughness -----
    rough = (
        0.932
        - 0.130 * damp
        - 0.060 * core
        - 0.040 * tide
        + 0.020 * fine
        + 0.030 * (bump - 0.5)
        + 0.020 * medium
        - 0.022 * (tone - 0.5)
    )
    rough = np.clip(rough, 0.62, 0.97)

    save_albedo(out_dir / "albedo_final.png", rgb)
    save_roughness(out_dir / "roughness_final.png", rough)
    print("  carpet: mean albedo sRGB =",
          tuple(int(v * 255) for v in rgb.reshape(-1, 3).mean(axis=0)),
          " damp area ~%.1f%%" % (float(damp.mean()) * 100.0),
          " rough mean/std = %.3f/%.3f" % (float(rough.mean()), float(rough.std())),
          " normal xy rms = %.3f" % xy_rms)


# ---------------------------------------------------------------------------
# Ceiling
# ---------------------------------------------------------------------------

def build_ceiling():
    print("Generating ceiling ...")
    rng = np.random.default_rng(SEED + 3)
    tiles = 4
    ts = N // tiles  # 512 px per 0.5 m tile
    ys, xs = np.mgrid[0:N, 0:N].astype(np.float32)

    # Distance to nearest tile boundary and per-tile coordinates.
    tx = (xs // ts).astype(np.int32)
    ty = (ys // ts).astype(np.int32)
    lx = xs - tx * ts
    ly = ys - ty * ts
    dx_edge = np.minimum(lx, ts - 1 - lx)
    dy_edge = np.minimum(ly, ts - 1 - ly)
    db = np.minimum(dx_edge, dy_edge).astype(np.float32)

    # ----- per-tile random detail -----
    trng = np.random.default_rng(SEED + 31)
    tile_count = tiles * tiles
    tile_bright = trng.uniform(-0.030, 0.032, tile_count).astype(np.float32)
    tile_warm = trng.uniform(-1.0, 1.0, tile_count).astype(np.float32)
    tile_dirty = trng.uniform(0.0, 1.0, tile_count).astype(np.float32)
    tile_idx = ty * tiles + tx

    # Pore field: many tiny pinholes plus a few larger acoustic perforations.
    pores = np.zeros((N, N), dtype=np.float32)
    pore_small = np.zeros((N, N), dtype=np.float32)
    for ty_i in range(tiles):
        for tx_i in range(tiles):
            y0, x0 = ty_i * ts, tx_i * ts
            n_small = 1150
            py = trng.integers(8, ts - 8, n_small)
            px = trng.integers(8, ts - 8, n_small)
            pore_small[y0 + py, x0 + px] = trng.uniform(0.45, 1.0, n_small).astype(np.float32)
            n_large = 90
            py = trng.integers(10, ts - 10, n_large)
            px = trng.integers(10, ts - 10, n_large)
            pores[y0 + py, x0 + px] = trng.uniform(0.5, 1.0, n_large).astype(np.float32)
    pore_small = gaussian_blur_periodic(pore_small, 0.75)
    pores = gaussian_blur_periodic(pores, 1.15)
    pore_small = np.clip(pore_small / max(1e-6, np.percentile(pore_small, 99.5)) * 0.9, 0, 1)
    pores = np.clip(pores / max(1e-6, np.percentile(pores, 99.5)) * 0.9, 0, 1)

    # Fissures / worm holes drawn with PIL for crisp little grooves.
    fissure_img = Image.new("L", (N, N), 0)
    fdraw = ImageDraw.Draw(fissure_img)
    frng = np.random.default_rng(SEED + 32)
    for ty_i in range(tiles):
        for tx_i in range(tiles):
            margin = 16
            for _ in range(28):
                x = frng.uniform(margin, ts - margin)
                y = frng.uniform(margin, ts - margin)
                ang = frng.uniform(0, 2 * math.pi)
                steps = int(frng.integers(5, 22))
                val = int(frng.uniform(95, 190))
                width = 1 if frng.random() < 0.72 else 2
                for _step in range(steps):
                    nx = x + math.cos(ang) * frng.uniform(1.8, 4.2)
                    ny = y + math.sin(ang) * frng.uniform(1.8, 4.2)
                    if not (margin <= nx <= ts - margin and margin <= ny <= ts - margin):
                        break
                    fdraw.line((tx_i * ts + x, ty_i * ts + y,
                                tx_i * ts + nx, ty_i * ts + ny),
                               fill=val, width=width)
                    x, y = nx, ny
                    ang += frng.uniform(-0.55, 0.55)
    fissure = np.asarray(fissure_img, dtype=np.float32) / 255.0
    fissure = gaussian_blur_periodic(fissure, 0.45)
    # A few broader shallow fissure smears.
    fissure_soft = gaussian_blur_periodic(fissure, 1.6)

    # ----- periodic mineral-fibre and stain fields -----
    broad = band_noise(N, rng, 1.0, 5.5, beta=1.05)
    medium = band_noise(N, rng, 6.0, 32.0, beta=0.75)
    puff = band_noise(N, rng, 12.0, 62.0, beta=0.55)
    wisp = band_noise(N, rng, 35.0, 180.0, beta=0.35, aniso=(0.55, 1.0))
    fine = band_noise(N, rng, 150.0, 780.0, beta=0.0)

    stain_raw = 0.62 * band_noise(N, rng, 1.0, 6.0, beta=1.15) + \
                0.38 * band_noise(N, rng, 5.0, 20.0, beta=0.85)
    stain_raw = (stain_raw - stain_raw.mean()) / stain_raw.std()
    yellow = smoothstep(0.15, 1.75, stain_raw)   # yellowed/water-damaged areas

    # One subtle, irregular tan water ring near a corner of the repeat.
    ring = np.zeros((N, N), dtype=np.float32)
    for (cx, cy, r0, amp) in ((1470.0, 1660.0, 132.0, 1.0),
                              (480.0, 430.0, 68.0, 0.55)):
        for ox in (-N, 0, N):
            for oy in (-N, 0, N):
                dxx = xs - (cx + ox)
                dyy = ys - (cy + oy)
                rr = np.sqrt(dxx * dxx + dyy * dyy)
                theta = np.arctan2(dyy, dxx)
                rw = r0 * (1.0 + 0.09 * np.sin(theta * 3.0 + cx * 0.02)
                           + 0.05 * np.sin(theta * 7.0 + 1.3))
                edge = np.exp(-((rr - rw) / 5.0) ** 2)
                inner = smoothstep(rw, rw - 14.0, rr) * 0.25
                ring += amp * (edge + inner * 0.30)
    ring = np.clip(ring, 0.0, 1.0)
    # Modulate the ring with noise so it is broken and aged, not graphic.
    ring *= (0.55 + 0.45 * smoothstep(-0.8, 0.9, medium))

    # ----- tile face albedo -----
    face_base = np.array([0.800, 0.785, 0.698], dtype=np.float32)  # mineral off-white
    tb = tile_bright[tile_idx]
    tw = tile_warm[tile_idx]
    td = tile_dirty[tile_idx]
    tile_col = face_base[None, None, :] * (1.0 + tb[..., None])
    # Slight warm/cool tile-to-tile drift, and occasional slightly dingier tile.
    tile_col[..., 0] *= (1.0 + 0.010 * tw)
    tile_col[..., 2] *= (1.0 - 0.018 * tw)
    tile_col *= (1.0 - 0.022 * td[..., None])

    mottle = (1.0 + 0.030 * broad[..., None] + 0.024 * medium[..., None]
              + 0.028 * puff[..., None] + 0.022 * wisp[..., None]
              + 0.016 * fine[..., None])
    face = tile_col * mottle

    # Yellowed damp patches.
    face = mix(face, face * np.array([0.965, 0.925, 0.780], dtype=np.float32),
               yellow[..., None] * 0.44)
    # Brownish water rings, faint.
    face = mix(face, face * np.array([0.80, 0.72, 0.55], dtype=np.float32),
               np.clip(ring * 0.20, 0, 0.22))
    # Stains drift a little across tile boundaries naturally.

    # Pores & fissures darken and tint the mineral face.
    pore_dark = np.clip(0.70 * pore_small + 0.85 * pores, 0, 1)
    face = mix(face, face * np.array([0.42, 0.40, 0.34], dtype=np.float32),
               pore_dark * 0.55)
    face = mix(face, face * np.array([0.46, 0.43, 0.36], dtype=np.float32),
               np.clip(fissure * 0.85 + fissure_soft * 0.35, 0, 1))

    # ----- T-bar grid + tile bevel/shadow -----
    grid_half = 5.2          # px half-width of the visible T-bar face (about 10 mm at 2 m / 2048 px)
    bar = 1.0 - smoothstep(grid_half - 1.3, grid_half + 0.45, db)
    outside = 1.0 - bar
    edge_dark = np.exp(-((np.maximum(db - grid_half, 0.0)) / 4.6) ** 2) * outside
    bevel = (1.0 - smoothstep(grid_half, grid_half + 10.0, db)) * outside
    contact = np.exp(-((db - grid_half) / 0.9) ** 2) * outside

    # Bevel and contact shadow on tile edges.
    face = face * (1.0 - 0.25 * edge_dark[..., None] - 0.14 * bevel[..., None])
    face = face * (1.0 - 0.24 * contact[..., None])
    # Slight grime accumulation in the grid recess.
    face = face * (1.0 - 0.05 * edge_dark[..., None] * (0.5 + 0.5 * medium[..., None]))

    # Brushed/anodised T-bar metal, slightly yellowed by age.
    bar_base = np.array([0.565, 0.555, 0.490], dtype=np.float32)
    core = 1.0 - smoothstep(0.0, grid_half, db)
    bar_col = bar_base[None, None, :] * (
        0.93 + 0.015 * medium[..., None] + 0.012 * fine[..., None]
        + 0.045 * yellow[..., None])
    bar_col = bar_col + 0.070 * core[..., None] * np.array([1.0, 0.99, 0.93], dtype=np.float32)
    # Darkened grimy edges where the bar meets the tile.
    edge_bar = smoothstep(grid_half - 2.0, grid_half - 0.2, db) * bar
    bar_col = bar_col * (1.0 - 0.18 * edge_bar[..., None])
    # Dust/grime drifts on the metal.
    grime = smoothstep(0.1, 1.5, medium) * 0.12
    bar_col = bar_col * (1.0 - grime[..., None])
    # Tiny bright metal glints.
    bar_col = bar_col * (1.0 + 0.025 * fine[..., None])

    rgb = face * outside[..., None] + bar_col * bar[..., None]

    # Overall subtle age mottling.
    rgb = rgb * (1.0 - 0.015 * smoothstep(0.2, 1.8, broad)[..., None])

    # ----- height & normal -----
    tile_height = (
        0.46
        + 0.050 * puff
        + 0.038 * wisp
        + 0.030 * medium
        + 0.030 * fine
        - 0.075 * pore_small
        - 0.130 * pores
        - 0.190 * fissure
        - 0.070 * fissure_soft
        - 0.095 * bevel
    )
    dome = np.sqrt(np.clip(1.0 - (db / max(grid_half, 1e-3)) ** 2, 0.0, 1.0))
    bar_height = 0.655 + 0.080 * dome + 0.008 * fine + 0.008 * medium
    height = tile_height * outside + bar_height * bar
    # Subtle tile-level sag around the panel weight: very shallow smooth dip.
    out_dir = OUTPUT_DIR / "ceiling"
    out_dir.mkdir(parents=True, exist_ok=True)
    normal = height_to_normal(height, strength=2.8)
    xy_rms = save_normal(out_dir / "normal_final.png", normal)

    # ----- roughness -----
    tile_rough = (
        0.925
        + 0.020 * medium
        + 0.016 * fine
        + 0.025 * fissure
        + 0.020 * pore_dark
        + 0.015 * yellow
        - 0.020 * ring * 0.5
    )
    bar_rough = (
        0.515
        + 0.055 * medium
        + 0.035 * fine
        + 0.080 * grime
        + 0.060 * edge_bar
        - 0.030 * core
    )
    rough = np.clip(tile_rough * outside + bar_rough * bar, 0.38, 0.97)

    save_albedo(out_dir / "albedo_final.png", rgb)
    save_roughness(out_dir / "roughness_final.png", rough)
    print("  ceiling: mean albedo sRGB =",
          tuple(int(v * 255) for v in rgb.reshape(-1, 3).mean(axis=0)),
          " rough mean/std = %.3f/%.3f" % (float(rough.mean()), float(rough.std())),
          " normal xy rms = %.3f" % xy_rms)


# ---------------------------------------------------------------------------
# Default fallback surface
# ---------------------------------------------------------------------------

def build_default():
    print("Generating default ...")
    rng = np.random.default_rng(SEED + 4)
    broad = band_noise(N, rng, 1.0, 6.0, beta=1.0)
    medium = band_noise(N, rng, 8.0, 40.0, beta=0.8)
    fine = band_noise(N, rng, 110.0, 650.0, beta=0.0)
    orange_peel = band_noise(N, rng, 55.0, 320.0, beta=0.0)

    base = np.array([0.800, 0.786, 0.728], dtype=np.float32)
    rgb = base[None, None, :] * (
        1.0 + 0.030 * broad[..., None] + 0.022 * medium[..., None]
        + 0.012 * fine[..., None])
    # Faint warm paint yellowing.
    rgb = mix(rgb, rgb * np.array([0.96, 0.93, 0.82], dtype=np.float32),
              smoothstep(0.0, 1.8, broad)[..., None] * 0.55)

    height = 0.14 * orange_peel + 0.045 * fine + 0.06 * medium + 0.08 * broad
    out_dir = OUTPUT_DIR / "default"
    out_dir.mkdir(parents=True, exist_ok=True)
    normal = height_to_normal(height, strength=1.8)
    xy_rms = save_normal(out_dir / "normal_final.png", normal)

    rough = np.clip(0.76 + 0.035 * medium + 0.02 * fine + 0.03 * broad, 0.55, 0.9)

    save_albedo(out_dir / "albedo_final.png", rgb)
    save_roughness(out_dir / "roughness_final.png", rough)
    print("  default: mean albedo sRGB =",
          tuple(int(v * 255) for v in rgb.reshape(-1, 3).mean(axis=0)),
          " rough mean/std = %.3f/%.3f" % (float(rough.mean()), float(rough.std())),
          " normal xy rms = %.3f" % xy_rms)


def main():
    OUTPUT_DIR.mkdir(parents=True, exist_ok=True)
    build_wallpaper()
    build_carpet()
    build_ceiling()
    build_default()
    print("Done. Wrote PBR texture sets to", OUTPUT_DIR)


if __name__ == "__main__":
    main()
