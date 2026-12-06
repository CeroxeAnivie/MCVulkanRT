"""
MCVulkanRT 60-Second Experimental RTXPT Trailer Compositor & Assembler.

Elevated SIGGRAPH / Minimalist Cinema / Tech-Keynote aesthetic:
  - 2x supersampled typography & hairline vector graphics downsampled via Lanczos for razor-sharp kerning.
  - Full-frame 16:9 (zero fake cinema black bars) preserving authentic real-time presence.
  - Subtle optical vignette + whisper-clean contrast framing so pure-white typography breathes over any luminance.
  - Wide-tracked uppercase micro-kickers ("EXPERIMENTAL RTXPT · REAL-TIME RAY TRACING") paired with bold
    high-luminance white headlines locked to a strict 90% right-aligned editorial grid.
  - Precision audio slicing (--bgm-start 82.0 for "Crystal Skies (Sped Up).mp3" 82s -> 142s):
      00:00.0 - 00:05.5  Ethereal crystal intro + Monumental Opening Lockup
      00:05.5 - 00:14.5  00:09.0 vacuum -> 00:10.0 drop (center of the aligned RTX OFF / ON wipe)
      00:14.5 - 00:45.0  Core RTXPT feature showcase (Penumbra, Water, Caustics, Rain Specular, Dynamic Lights)
      00:45.0 - 00:53.5  HUD-free flight -> 00:48.0 drum cut -> live Gaussian-blurred Experimental Preview matrix
      00:53.5 - 01:00.0  6.5s pure void-black outro with exact-coordinate closing brand bookend
"""

from __future__ import annotations

import argparse
import json
import math
import os
import shutil
import subprocess
import tempfile
import wave
from pathlib import Path
from typing import Any

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont


def find_ffmpeg(explicit: str | None) -> str:
    if explicit and os.path.isfile(explicit):
        return explicit
    found = shutil.which("ffmpeg")
    if found:
        return found
    try:
        import imageio_ffmpeg  # type: ignore

        return imageio_ffmpeg.get_ffmpeg_exe()
    except Exception as exc:
        raise RuntimeError("FFmpeg not found on PATH and imageio_ffmpeg is unavailable.") from exc


def load_font(size: int, weight: str = "regular", cjk: bool = False) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    win_fonts = Path(os.environ.get("WINDIR", r"C:\Windows")) / "Fonts"
    if cjk:
        candidates = [
            win_fonts / ("msyhbd.ttc" if weight in ("bold", "semibold") else "msyhl.ttc"),
            win_fonts / "msyh.ttc",
            win_fonts / "Deng.ttf",
            win_fonts / "simhei.ttf",
        ]
    else:
        if weight.startswith("var"):
            # Variable Segoe UI: "var<weight>_<optical size>", e.g. "var300_36" (Light Display).
            try:
                wght, opsz = (int(part) for part in weight[3:].split("_"))
                font = ImageFont.truetype(str(win_fonts / "SegUIVar.ttf"), size)
                font.set_variation_by_axes([wght, opsz])
                return font
            except (OSError, AttributeError, ValueError):
                candidates = [win_fonts / "segoeuil.ttf", win_fonts / "segoeui.ttf", win_fonts / "arial.ttf"]
        elif weight == "comparison":
            try:
                font = ImageFont.truetype(str(win_fonts / "SegUIVar.ttf"), size)
                # At trailer size, 680 gives stems about 30% thinner than Segoe UI Black.
                font.set_variation_by_axes([680, 16])
                return font
            except (OSError, AttributeError, ValueError):
                candidates = [win_fonts / "segoeuib.ttf", win_fonts / "arialbd.ttf"]
        elif weight == "bold":
            candidates = [win_fonts / "seguisb.ttf", win_fonts / "segoeuib.ttf", win_fonts / "arialbd.ttf"]
        elif weight == "semibold":
            candidates = [win_fonts / "seguisb.ttf", win_fonts / "segoeui.ttf", win_fonts / "arial.ttf"]
        elif weight == "light":
            candidates = [win_fonts / "segoeuil.ttf", win_fonts / "segoeuisl.ttf", win_fonts / "segoeui.ttf", win_fonts / "arial.ttf"]
        else:
            candidates = [win_fonts / "segoeuisl.ttf", win_fonts / "segoeui.ttf", win_fonts / "arial.ttf"]
    for path in candidates:
        if path.is_file():
            try:
                return ImageFont.truetype(str(path), size)
            except OSError:
                continue
    return ImageFont.load_default()


def measure_tracked_text(draw: ImageDraw.ImageDraw, text: str, font: Any, tracking_px: float) -> tuple[float, float]:
    if not text:
        return 0.0, 0.0
    if tracking_px <= 0.0:
        bb = draw.textbbox((0, 0), text, font=font)
        return float(bb[2] - bb[0]), float(bb[3] - bb[1])
    total_w = 0.0
    max_h = 0.0
    for idx, ch in enumerate(text):
        bb = draw.textbbox((0, 0), ch, font=font)
        adv = draw.textlength(ch, font=font)
        total_w += adv + (tracking_px if idx < len(text) - 1 else 0.0)
        max_h = max(max_h, float(bb[3] - bb[1]))
    return total_w, max_h


def draw_tracked_text(
    canvas: Image.Image,
    xy: tuple[float, float],
    text: str,
    font: Any,
    fill: tuple[int, int, int, int] = (252, 254, 255, 255),
    tracking_px: float = 0.0,
    shadow_alpha: int = 135,
    shadow_blur: float = 6.0,
) -> None:
    if not text:
        return
    x, y = xy
    if shadow_alpha > 0:
        shadow_layer = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
        sd = ImageDraw.Draw(shadow_layer)
        cx = x
        for ch in text:
            sd.text((cx, y + max(2.0, shadow_blur * 0.35)), ch, font=font, fill=(0, 0, 0, shadow_alpha))
            cx += sd.textlength(ch, font=font) + tracking_px
        shadow_layer = shadow_layer.filter(ImageFilter.GaussianBlur(radius=shadow_blur))
        canvas.alpha_composite(shadow_layer)

    draw = ImageDraw.Draw(canvas)
    cx = x
    for ch in text:
        draw.text((cx, y), ch, font=font, fill=fill)
        cx += draw.textlength(ch, font=font) + tracking_px


def make_monumental_lockup(
    w: int,
    h: int,
    main_text: str,
    sub_text: str = "",
    foot_text: str = "",
    show_experimental_pill: bool = False,
    y_center_ratio: float = 0.43,
    shadow: int = 125,
) -> Image.Image:
    """2x supersampled Apple/SIGGRAPH monumental centered brand lockup."""
    sw, sh = w * 2, h * 2
    img = Image.new("RGBA", (sw, sh), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)

    f_pill = load_font(max(20, int(sh * 0.019)), weight="semibold")
    f_main = load_font(max(44, int(sh * 0.092)), weight="bold")
    f_sub = load_font(max(22, int(sh * 0.024)), weight="light")
    f_foot = load_font(max(20, int(sh * 0.022)), weight="regular")

    # Optional whisper-thin "EXPERIMENTAL BUILD" badge above main title
    if show_experimental_pill:
        pill_text = "EXPERIMENTAL BUILD · RTXPT"
        track = sh * 0.0045
        pw, _ = measure_tracked_text(draw, pill_text, f_pill, track)
        glyph_bounds = [draw.textbbox((0, 0), char, font=f_pill) for char in pill_text if not char.isspace()]
        ink_top = min(bounds[1] for bounds in glyph_bounds)
        ink_bottom = max(bounds[3] for bounds in glyph_bounds)
        pad_x, pad_y = sh * 0.022, sh * 0.011
        box_w, box_h = pw + pad_x * 2, ink_bottom - ink_top + pad_y * 2
        bx = (sw - box_w) / 2.0
        by = sh * (y_center_ratio - 0.115) - box_h / 2.0
        draw.rounded_rectangle(
            [bx, by, bx + box_w, by + box_h],
            radius=box_h / 2.0,
            fill=(10, 14, 22, 92 if shadow > 0 else 0),
            outline=(235, 245, 255, 130),
            width=max(2, sh // 900),
        )
        draw_tracked_text(
            img, (bx + pad_x, by + pad_y - ink_top), pill_text, f_pill,
            fill=(232, 244, 255, 235), tracking_px=track, shadow_alpha=0,
        )

    # Monumental hero title
    if main_text:
        track_m = sh * 0.0035
        mw, mh = measure_tracked_text(draw, main_text, f_main, track_m)
        mx = (sw - mw) / 2.0
        my = sh * y_center_ratio - mh / 2.0
        draw_tracked_text(
            img, (mx, my), main_text, f_main,
            fill=(255, 255, 255, 255), tracking_px=track_m, shadow_alpha=shadow, shadow_blur=10.0,
        )
        # Ultra-fine center hairline divider
        line_y = my + mh + sh * 0.032
        line_half = min(mw * 0.24, sw * 0.085)
        draw.line([(sw / 2.0 - line_half, line_y), (sw / 2.0 + line_half, line_y)],
                  fill=(255, 255, 255, 115), width=max(2, sh // 900))
        cursor_y = line_y + sh * 0.028
    else:
        cursor_y = sh * (y_center_ratio + 0.065)

    if sub_text:
        track_s = sh * 0.0052
        sub_w, sub_h = measure_tracked_text(draw, sub_text, f_sub, track_s)
        draw_tracked_text(
            img, ((sw - sub_w) / 2.0, cursor_y), sub_text, f_sub,
            fill=(232, 240, 246, 242), tracking_px=track_s, shadow_alpha=shadow, shadow_blur=7.0,
        )
        cursor_y += sub_h + sh * 0.026

    if foot_text:
        track_f = sh * 0.0022
        fw, _ = measure_tracked_text(draw, foot_text, f_foot, track_f)
        draw_tracked_text(
            img, ((sw - fw) / 2.0, sh * 0.845 if shadow > 0 else cursor_y + sh * 0.015), foot_text, f_foot,
            fill=(210, 222, 232, 205), tracking_px=track_f, shadow_alpha=shadow, shadow_blur=6.0,
        )

    return img.resize((w, h), Image.Resampling.LANCZOS)


def make_editorial_right_overlay(
    w: int,
    h: int,
    kicker_en: str,
    title_en: str,
    title_zh: str = "",
    bilingual: bool = False,
) -> Image.Image:
    """
    2x supersampled asymmetric right-aligned editorial grid locked to x_right = 90.5% width:
      - Delicate vertical 2px white accent bar on the far right edge
      - Wide-tracked uppercase micro-kicker
      - Pure-white semibold headline
      - Optional understated translucent Chinese caption
    """
    sw, sh = w * 2, h * 2
    img = Image.new("RGBA", (sw, sh), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)

    bar_x = sw * 0.916
    right_x = sw * 0.902
    y_kicker = sh * 0.742
    y_title = sh * 0.782

    f_kicker = load_font(max(22, int(sh * 0.021)), weight="semibold")
    f_title = load_font(max(38, int(sh * 0.052)), weight="bold")
    kicker_track = sh * 0.0042

    top_y = y_kicker
    bottom_y = y_title + sh * 0.062

    if kicker_en:
        kw, _ = measure_tracked_text(draw, kicker_en, f_kicker, kicker_track)
        draw_tracked_text(
            img, (right_x - kw, y_kicker), kicker_en, f_kicker,
            fill=(220, 236, 248, 228), tracking_px=kicker_track, shadow_alpha=145, shadow_blur=7.0,
        )
    if title_en:
        tw, th = measure_tracked_text(draw, title_en, f_title, sh * 0.0012)
        draw_tracked_text(
            img, (right_x - tw, y_title), title_en, f_title,
            fill=(255, 255, 255, 255), tracking_px=sh * 0.0012, shadow_alpha=165, shadow_blur=9.0,
        )
        y_zh = y_title + th + sh * 0.018
        bottom_y = y_title + th + sh * 0.008
    else:
        y_zh = y_title + sh * 0.055

    if bilingual and title_zh:
        f_zh = load_font(max(22, int(sh * 0.025)), weight="regular", cjk=True)
        zw, zh_h = measure_tracked_text(draw, title_zh, f_zh, sh * 0.0015)
        draw_tracked_text(
            img, (right_x - zw, y_zh), title_zh, f_zh,
            fill=(222, 232, 240, 218), tracking_px=sh * 0.0015, shadow_alpha=155, shadow_blur=7.0,
        )
        bottom_y = y_zh + zh_h + sh * 0.004

    # Minimalist vertical architectural anchor bar (pure white hairline)
    bar_w = max(3, sw // 960)
    draw.rectangle([bar_x, top_y, bar_x + bar_w, bottom_y], fill=(240, 248, 255, 195))

    return img.resize((w, h), Image.Resampling.LANCZOS)


def make_experimental_spec_overlay(
    w: int, h: int, bilingual: bool = False, dlss_generating: bool = False
) -> Image.Image:
    """2x supersampled SIGGRAPH / tech-keynote Experimental Preview matrix floating over live Gaussian blur."""
    sw, sh = w * 2, h * 2
    img = Image.new("RGBA", (sw, sh), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)

    # Subtle dark atmospheric scrim (24% opacity) for effortless white-on-bokeh legibility
    draw.rectangle([0, 0, sw, sh], fill=(6, 10, 16, 62))

    f_tag = load_font(max(20, int(sh * 0.019)), weight="semibold")
    f_head = load_font(max(44, int(sh * 0.056)), weight="bold")
    f_col = load_font(max(24, int(sh * 0.024)), weight="semibold")
    f_val = load_font(max(24, int(sh * 0.026)), weight="light")

    tag = "EXPERIMENTAL PREVIEW · RTXPT 8.0"
    tw, _ = measure_tracked_text(draw, tag, f_tag, sh * 0.0048)
    draw_tracked_text(
        img, ((sw - tw) / 2.0, sh * 0.145), tag, f_tag,
        fill=(195, 224, 248, 230), tracking_px=sh * 0.0048, shadow_alpha=110, shadow_blur=6.0,
    )

    heading = "MCVulkanRT Architecture"
    hw, _ = measure_tracked_text(draw, heading, f_head, sh * 0.0015)
    draw_tracked_text(
        img, ((sw - hw) / 2.0, sh * 0.195), heading, f_head,
        fill=(255, 255, 255, 255), tracking_px=sh * 0.0015, shadow_alpha=130, shadow_blur=9.0,
    )

    if bilingual:
        f_zh = load_font(max(22, int(sh * 0.025)), weight="regular", cjk=True)
        zh = "实验性实时硬件光追 · 原生画质保真"
        zw, _ = measure_tracked_text(draw, zh, f_zh, sh * 0.0015)
        draw_tracked_text(
            img, ((sw - zw) / 2.0, sh * 0.278), zh, f_zh,
            fill=(220, 232, 242, 220), tracking_px=sh * 0.0015, shadow_alpha=110, shadow_blur=6.0,
        )

    columns = [
        ("PIPELINE", ["Native OpenGL", "D3D12 RTXPT", "Zero-Copy Interop"]),
        ("OPTICS & RT", ["Hardware Shadows", "Sun Penumbra", "IOR & Caustics"]),
        ("LIGHTING", ["Colored Dynamic", "Wet Specular", "Atmospheric Fog"]),
        ("STATUS", ["Experimental WIP", "DLSS 2x Frame Gen" if dlss_generating else "Minecraft 26.2 Fabric", "Windows x64 RTX"]),
    ]

    margin_x = sw * 0.085
    usable_w = sw - 2 * margin_x
    col_w = usable_w / len(columns)
    header_y = sh * 0.395
    rule_y = sh * 0.455

    draw.line([(margin_x, rule_y), (sw - margin_x, rule_y)], fill=(255, 255, 255, 110), width=max(2, sh // 900))

    for i, (col_title, rows) in enumerate(columns):
        cx = margin_x + col_w * (i + 0.5)
        cw, _ = measure_tracked_text(draw, col_title, f_col, sh * 0.0038)
        draw_tracked_text(
            img, (cx - cw / 2.0, header_y), col_title, f_col,
            fill=(205, 228, 246, 238), tracking_px=sh * 0.0038, shadow_alpha=110, shadow_blur=6.0,
        )
        for r_idx, text in enumerate(rows):
            ry = sh * (0.505 + r_idx * 0.095)
            vw, _ = measure_tracked_text(draw, text, f_val, sh * 0.001)
            draw_tracked_text(
                img, (cx - vw / 2.0, ry), text, f_val,
                fill=(248, 251, 255, 245), tracking_px=sh * 0.001, shadow_alpha=120, shadow_blur=7.0,
            )

    return img.resize((w, h), Image.Resampling.LANCZOS)


def _tracked_ink(draw: ImageDraw.ImageDraw, text: str, font: Any, track: float) -> tuple[float, float, float]:
    """Ink left/right offsets from the text origin plus the tracked advance width.

    Measured from a real rasterization (not FreeType metrics), so the hairline and the mirrored
    right-hand tag lock to the true first/last visible pixel.
    """
    pad = int(font.size * 0.5)
    layer = Image.new("L", (int(font.size * (len(text) + 1) * 1.4) + pad * 2, int(font.size * 2.4)), 0)
    ldraw = ImageDraw.Draw(layer)
    baseline = font.size * 1.6
    x = float(pad)
    for ch in text:
        ldraw.text((x, baseline), ch, font=font, anchor="ls", fill=255)
        x += ldraw.textlength(ch, font=font) + track
    advance = x - track - pad
    cols = np.nonzero(np.asarray(layer).max(axis=0) > 28)[0]
    return float(cols.min() - pad), float(cols.max() - pad), advance


def _cap_height(font: Any) -> float:
    """Rasterized cap height of the font, so rows stack on true ink, not on font metrics."""
    layer = Image.new("L", (int(font.size * 2), int(font.size * 2)), 0)
    baseline = font.size * 1.5
    ImageDraw.Draw(layer).text((font.size * 0.3, baseline), "R", font=font, anchor="ls", fill=255)
    rows = np.nonzero(np.asarray(layer).max(axis=1) > 28)[0]
    return float(baseline - rows.min())


def _draw_baseline_tracked(
    draw: ImageDraw.ImageDraw, x: float, baseline: float, text: str, font: Any,
    fill: tuple[int, int, int, int], track: float,
) -> None:
    for ch in text:
        draw.text((x, baseline), ch, font=font, anchor="ls", fill=fill)
        x += draw.textlength(ch, font=font) + track


def make_comparison_label(w: int, h: int, enabled: bool) -> Image.Image:
    """
    Minimal corner state tag for the RTX comparison, separate from the captured gameplay UI.

    Composition (2x supersampled, mirrored across the frame for ON/OFF):
      row 1  live dot (filled mint for ON, hollow ring for OFF) + wide-tracked micro kicker
      row 2  "RTX ON" / "RTX OFF" in Light Display weight - airy, editorial, never blocky
      row 3  hairline across the exact ink width of row 2, with a short accent tick at the outer edge
    """
    sw, sh = w * 2, h * 2
    img = Image.new("RGBA", (sw, sh), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)

    state = "ON" if enabled else "OFF"
    main_text = f"RTX {state}"
    kicker_text = "RAY TRACING"
    accent = (146, 244, 176) if enabled else (226, 234, 243)
    ink = (250, 252, 255)

    f_kicker = load_font(4 * round(sh * 0.0048), weight="var600_20")
    f_main = load_font(4 * round(sh * 0.0172), weight="var300_36")
    kicker_track = f_kicker.size * 0.34
    main_track = f_main.size * 0.035

    k_left, k_right, _ = _tracked_ink(draw, kicker_text, f_kicker, kicker_track)
    m_left, m_right, _ = _tracked_ink(draw, main_text, f_main, main_track)
    k_cap_h, m_cap_h = _cap_height(f_kicker), _cap_height(f_main)
    ink_w = m_right - m_left

    # Grid anchors: left tag ink starts at 7.9% width, right tag ink ends at 92.1% width.
    if enabled:
        x0 = sw * 0.079
        main_x = x0 - m_left
        rule_x0, rule_x1 = x0, x0 + ink_w
    else:
        x1 = sw * 0.921
        main_x = x1 - m_right
        rule_x0, rule_x1 = x1 - ink_w, x1

    top = sh * 0.078
    k_base = top + k_cap_h
    m_top = top + k_cap_h + sh * 0.021
    m_base = m_top + m_cap_h
    rule_y = m_base + sh * 0.023

    # Row 1: live dot + micro kicker, mirrored so the dot always sits on the outer edge.
    dot_d = sh * 0.0090
    dot_gap = sh * 0.0095
    dot_cy = top + k_cap_h / 2.0
    if enabled:
        dot_x = x0
        kicker_x = dot_x + dot_d + dot_gap - k_left
    else:
        dot_x = x1 - dot_d
        kicker_x = dot_x - dot_gap - k_right
    dot_box = [dot_x, dot_cy - dot_d / 2.0, dot_x + dot_d, dot_cy + dot_d / 2.0]

    # Soft optical shadow so pure-white type survives bright sky and water.
    shadow = Image.new("RGBA", (sw, sh), (0, 0, 0, 0))
    sdraw = ImageDraw.Draw(shadow)
    _draw_baseline_tracked(sdraw, kicker_x, k_base + sh * 0.002, kicker_text, f_kicker,
                           (0, 0, 0, 170), kicker_track)
    _draw_baseline_tracked(sdraw, main_x, m_base + sh * 0.004, main_text, f_main,
                           (0, 0, 0, 190), main_track)
    img.alpha_composite(shadow.filter(ImageFilter.GaussianBlur(radius=sh * 0.0055)))

    if enabled:
        draw.ellipse(dot_box, fill=(*accent, 255))
    else:
        draw.ellipse(dot_box, outline=(*accent, 215), width=max(2, round(sh * 0.0013)))
    _draw_baseline_tracked(draw, kicker_x, k_base, kicker_text, f_kicker, (*ink, 222), kicker_track)
    _draw_baseline_tracked(draw, main_x, m_base, main_text, f_main, (*ink, 255), main_track)

    # Row 3: hairline over the exact ink width, accent tick at the outer edge.
    hair_w = max(2, round(sh * 0.0009))
    tick = ink_w * 0.17
    draw.line((rule_x0, rule_y, rule_x1, rule_y), fill=(240, 246, 252, 96), width=hair_w)
    if enabled:
        draw.line((rule_x0, rule_y, rule_x0 + tick, rule_y), fill=(*accent, 240), width=hair_w)
    else:
        draw.line((rule_x1 - tick, rule_y, rule_x1, rule_y), fill=(*accent, 200), width=hair_w)

    return img.resize((w, h), Image.Resampling.LANCZOS)


def comparison_filter() -> str:
    # Each PTS selects corresponding OFF/ON frames, not sequential takes.
    # Sweep from 3.60-5.40s in shot 02: center hits the 10.00s musical drop.
    # The top leads the bottom by 24% of picture height. Sweep beyond both edges.
    # The seam is a single cool-white hairline with a soft exponential glow - no colored bar.
    sweep = "st(0,clip((T-3.60)/1.80,0,1))"
    edge = "st(1,(W+0.24*H+4)*ld(0)*ld(0)*(3-2*ld(0))-0.12*H-2+0.24*(H/2-Y))"
    dist = "abs(X-ld(1))"
    seam = f"st(2,if(between(T,3.60,5.40),if(lt({dist},1.3),1,pow(clip(1-({dist}-1.3)/24,0,1),2)*0.38),0))"
    return "blend=" + ":".join(
        # gbrp plane order is G, B, R: keep the seam a neutral cool white in every channel.
        f"c{i}_expr='{sweep};{edge};{seam};if(lt(X,ld(1)),A,B)*(1-ld(2))+{tone}*ld(2)'"
        for i, tone in enumerate((246, 255, 238))
    ) + ":shortest=1"


def render_shot_with_overlays(
    ffmpeg: str,
    shot: dict[str, Any],
    src_path: Path,
    dst_path: Path,
    work_dir: Path,
    w: int,
    h: int,
    fps: int,
    bilingual: bool,
    realtime_trim: tuple[float, float] | None = None,
) -> float:
    dur = float(shot["durationSeconds"])
    sid = shot["id"]
    is_rgba = shot.get("format") == "rgba" and realtime_trim is None

    cmd = [ffmpeg, "-hide_banner", "-loglevel", "error", "-y"]
    if is_rgba:
        cmd += ["-f", "rawvideo", "-pixel_format", "rgba", "-video_size", f"{w}x{h}", "-framerate", str(fps), "-i", str(src_path)]
    elif realtime_trim is not None:
        t0, t1 = realtime_trim
        cmd += ["-ss", f"{t0:.3f}", "-t", f"{max(0.5, t1 - t0):.3f}", "-i", str(src_path)]
    else:
        cmd += ["-i", str(src_path)]

    off_file = shot.get("comparisonOffFile") if realtime_trim is None else None
    if off_file:
        if (shot.get("comparisonOffFrames") != shot.get("capturedFrames")
                or shot.get("verifiedRtFrames") != shot.get("capturedFrames")
                or shot.get("capturedFrames") != round(dur * fps)
                or shot.get("hudMode") != "CLEAN_NO_HUD"):
            raise ValueError(f"{sid}: comparison requires complete, verified, HUD-free takes")
        if shot.get("comparisonOffFormat") == "rgba":
            cmd += ["-f", "rawvideo", "-pixel_format", "rgba", "-video_size", f"{w}x{h}", "-framerate", str(fps)]
        cmd += ["-i", str(off_file)]

    overlays: list[tuple[Path, float, float]] = []
    title_en = shot.get("titleEn", "")
    kicker_en = shot.get("kickerEn", "")
    title_zh = shot.get("titleZh", "")

    if sid == "01_intro_crystal_cathedral":
        # Staggered monumental opening lockup during the ethereal crystal intro
        p_hero = work_dir / f"{sid}_hero.png"
        make_monumental_lockup(
            w, h, title_en, kicker_en, "Actual Gameplay Footage · Minecraft 26.2",
            show_experimental_pill=True, y_center_ratio=0.44, shadow=140,
        ).save(p_hero)
        overlays.append((p_hero, 0.45, max(2.2, dur - 0.55)))
    elif sid == "02_drop_rt_toggle":
        if off_file:
            for enabled, start, end in ((False, 0.35, 4.72), (True, 4.15, 6.15)):
                label = work_dir / f"comparison_{enabled}.png"
                make_comparison_label(w, h, enabled).save(label)
                overlays.append((label, start, end))
        p_ed = work_dir / f"{sid}_editorial.png"
        make_editorial_right_overlay(w, h, kicker_en, title_en, title_zh, bilingual=bilingual).save(p_ed)
        overlays.append((p_ed, 5.55, max(6.2, dur - 0.45)))
    elif sid == "08_realtime_dlss_and_outro_glide":
        # 0.0-3.0s (video 45.0-48.0s): DLSS 2x label; 3.0-8.5s (video 48.0-53.5s): live Gaussian-blur Experimental Card
        p_dlss = work_dir / f"{sid}_dlss.png"
        p_spec = work_dir / f"{sid}_spec.png"
        dlss_generating = realtime_trim is not None and shot.get("dlssGenerating") is True
        if not dlss_generating:
            kicker_en = "NATIVE OPENGL · D3D12 RTXPT"
            title_en = "Real-Time Hardware RT"
            title_zh = "原生 OpenGL · 实时硬件光追"
        make_editorial_right_overlay(w, h, kicker_en, title_en, title_zh, bilingual=bilingual).save(p_dlss)
        make_experimental_spec_overlay(w, h, bilingual=bilingual, dlss_generating=dlss_generating).save(p_spec)
        overlays.append((p_dlss, 0.25, 2.85))
        overlays.append((p_spec, 3.25, max(4.5, dur - 1.15)))
    elif title_en or kicker_en:
        p_ed = work_dir / f"{sid}_editorial.png"
        make_editorial_right_overlay(w, h, kicker_en, title_en, title_zh, bilingual=bilingual).save(p_ed)
        overlays.append((p_ed, 0.40, max(1.8, dur - 0.45)))

    for ov_path, _, _ in overlays:
        cmd += ["-loop", "1", "-framerate", str(fps), "-i", str(ov_path)]

    filters: list[str] = []
    prep = f"scale={w}:{h}:flags=lanczos,fps={fps},setsar=1,setpts=PTS-STARTPTS"
    on_prep = ("vflip," if is_rgba else "") + prep
    if off_file:
        off_prep = ("vflip," if shot.get("comparisonOffFormat") == "rgba" else "") + prep
        filters += [f"[0:v]{on_prep},format=gbrp[on]", f"[1:v]{off_prep},format=gbrp[off]",
                    f"[on][off]{comparison_filter()},vignette=PI/5.2:eval=init,format=rgba[v0]"]
    else:
        filters.append(f"[0:v]{on_prep},vignette=PI/5.2:eval=init,format=rgba[v0]")
    cur = "[v0]"

    # Shot 01: gentle 0.8s fade-in from pure void black
    if sid == "01_intro_crystal_cathedral":
        filters.append(f"{cur}fade=t=in:st=0:d=0.80[v0f]")
        cur = "[v0f]"

    # Shot 08: at t=3.00s (video 00:48.0 exact drum cut!), smoothly cross-dissolve into live Gaussian blur!
    if sid == "08_realtime_dlss_and_outro_glide" and dur > 4.0:
        blur_t = 3.00
        filters.append(f"{cur}split[vsharp][vblursrc]")
        filters.append("[vblursrc]gblur=sigma=20:steps=2,format=rgba,"
                       f"fade=t=in:st={blur_t:.2f}:d=0.65:alpha=1[vblur]")
        filters.append(f"[vsharp][vblur]overlay=0:0:shortest=1[vbg]")
        cur = "[vbg]"

    for idx, (_, t_in, t_out) in enumerate(overlays, start=2 if off_file else 1):
        fade_d = min(0.45, max(0.18, (t_out - t_in) * 0.22))
        ov_lbl = f"[ov{idx}]"
        out_lbl = f"[vc{idx}]"
        filters.append(
            f"[{idx}:v]format=rgba,"
            f"fade=t=in:st={t_in:.2f}:d={fade_d:.2f}:alpha=1,"
            f"fade=t=out:st={max(t_in + fade_d, t_out - fade_d):.2f}:d={fade_d:.2f}:alpha=1{ov_lbl}"
        )
        filters.append(f"{cur}{ov_lbl}overlay=0:0:shortest=1{out_lbl}")
        cur = out_lbl

    # Shot 08: 1.3s smooth cinematic fade to pure black into the 6.5s void-black outro
    if sid == "08_realtime_dlss_and_outro_glide" and dur > 2.5:
        filters.append(f"{cur}format=yuv420p,fade=t=out:st={dur - 1.30:.2f}:d=1.30[vout]")
    else:
        filters.append(f"{cur}format=yuv420p[vout]")

    frames = round(dur * fps)
    # Filters with frame synchronization can end a frame early. Keep edit points on the 60 fps grid.
    filters.append(f"[vout]tpad=stop_mode=clone:stop_duration=1,trim=end_frame={frames},settb=1/{fps},setpts=N[cut]")
    cmd += [
        "-filter_complex", ";".join(filters),
        "-map", "[cut]",
        "-frames:v", str(frames),
        "-r", str(fps), "-fps_mode", "cfr",
        "-c:v", "libx264", "-preset", "veryfast", "-crf", "14", "-pix_fmt", "yuv420p",
        str(dst_path),
    ]
    subprocess.run(cmd, check=True)
    return dur


def render_minimalist_outro(
    ffmpeg: str,
    dst_path: Path,
    work_dir: Path,
    w: int,
    h: int,
    fps: int,
    sub_line: str,
    foot_line: str,
    duration: float = 6.5,
) -> float:
    """
    6.5-second pure void-black outro closing the 60.0s arc:
      0.0 - 0.7s : Pure black breath
      0.7 - 4.9s : Exact-coordinate opening/closing bookend lockup ("MCVulkanRT")
      4.9 - 6.5s : Pure black musical decay tail
    """
    p_brand = work_dir / "outro_brand.png"
    make_monumental_lockup(
        w, h, "MCVulkanRT", sub_line, foot_line,
        show_experimental_pill=True, y_center_ratio=0.44, shadow=0,
    ).save(p_brand)

    filters = [
        f"color=c=black:s={w}x{h}:r={fps}:d={duration:.2f},format=rgba[bg]",
        f"[1:v]format=rgba,fade=t=in:st=0.70:d=0.60:alpha=1,fade=t=out:st={max(2.0, duration - 2.20):.2f}:d=0.65:alpha=1[brand]",
        f"[bg][brand]overlay=0:0:shortest=1,format=yuv420p,tpad=stop_mode=clone:stop_duration=1,trim=end_frame={round(duration * fps)},settb=1/{fps},setpts=N[vout]",
    ]
    cmd = [
        ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
        "-f", "lavfi", "-i", f"color=c=black:s={w}x{h}:r={fps}:d={duration:.2f}",
        "-loop", "1", "-framerate", str(fps), "-i", str(p_brand),
        "-filter_complex", ";".join(filters),
        "-map", "[vout]",
        "-t", f"{duration:.2f}",
        "-r", str(fps), "-fps_mode", "cfr",
        "-c:v", "libx264", "-preset", "veryfast", "-crf", "14", "-pix_fmt", "yuv420p",
        str(dst_path),
    ]
    subprocess.run(cmd, check=True)
    return duration


def main() -> None:
    parser = argparse.ArgumentParser(description="Assemble 60s MCVulkanRT Experimental RTXPT Trailer.")
    parser.add_argument("--manifest", required=True, help="Path to trailer-manifest.json")
    parser.add_argument("--replace-manifest", help="Replace matching shots with retakes from this manifest")
    parser.add_argument("--output", required=True, help="Output master MP4 path")
    parser.add_argument("--realtime-capture", default=None, help="Single OBS/FFmpeg capture MP4 (for realtime mode)")
    parser.add_argument("--bgm", default=None, help="Background music audio file (MP3/WAV/FLAC)")
    parser.add_argument("--bgm-start", type=float, default=82.0, help="Audio start offset in seconds (default 82.0 for Crystal Skies)")
    parser.add_argument("--bgm-volume", type=float, default=1.0, help="Linear audio amplitude multiplier, e.g. 0.5 for -6.02 dB")
    parser.add_argument("--bilingual", action="store_true", help="Include understated Chinese bilingual captions")
    parser.add_argument("--outro-sub", default="EXPERIMENTAL RTXPT · REAL-TIME RAY TRACING", help="Outro subtitle")
    parser.add_argument("--outro-foot", default="Minecraft 26.2 Fabric · Work in Progress", help="Outro footer line")
    parser.add_argument("--outro-duration", type=float, default=6.5, help="Pure-black outro duration in seconds")
    parser.add_argument("--ffmpeg", default=None, help="Explicit path to ffmpeg executable")
    args = parser.parse_args()
    if not math.isfinite(args.bgm_volume) or args.bgm_volume < 0:
        parser.error("--bgm-volume must be finite and nonnegative")

    ffmpeg = find_ffmpeg(args.ffmpeg)
    manifest_path = Path(args.manifest).resolve()
    manifest_dir = manifest_path.parent
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    w = int(manifest["width"])
    h = int(manifest["height"])
    fps = int(manifest["fps"])
    shots = manifest["shots"]
    if args.replace_manifest:
        if args.realtime_capture:
            parser.error("--replace-manifest requires individual internal captures")
        replacement_path = Path(args.replace_manifest).resolve()
        replacement = json.loads(replacement_path.read_text(encoding="utf-8"))
        if any(manifest[k] != replacement[k] for k in ("width", "height", "fps", "mode")):
            raise ValueError("Replacement capture format does not match the original timeline")
        others = {shot["id"]: shot for shot in replacement["shots"]}
        ids = {shot["id"] for shot in shots}
        if not others or not others.keys() <= ids:
            raise ValueError("Replacement manifest contains no retakes, or has unknown shot IDs")
        for original in shots:
            retake = others.get(original["id"])
            if retake:
                if retake["durationSeconds"] != original["durationSeconds"]:
                    raise ValueError(f"{original['id']}: retake changes the timeline")
                retake = {**retake, "file": str(replacement_path.parent / retake["file"])}
                if retake.get("comparisonOffFile"):
                    retake["comparisonOffFile"] = str(replacement_path.parent / retake["comparisonOffFile"])
                original.update(retake)

    out_path = Path(args.output).resolve()
    out_path.parent.mkdir(parents=True, exist_ok=True)

    with tempfile.TemporaryDirectory(prefix="mcv_trailer_60s_", dir=out_path.parent) as tmp:
        work = Path(tmp)
        segments: list[Path] = []
        total_sec = 0.0

        for idx, shot in enumerate(shots):
            seg_out = work / f"seg_{idx:02d}_{shot['id']}.mp4"
            if args.realtime_capture:
                src = Path(args.realtime_capture).resolve()
                trim = (float(shot["wallStartSeconds"]), float(shot["wallEndSeconds"]))
            else:
                rel = shot.get("file")
                if not rel:
                    raise RuntimeError(f"Shot {shot['id']} has no 'file' entry; pass --realtime-capture for realtime mode.")
                src = (manifest_dir / rel).resolve()
                trim = None
            if shot.get("comparisonOffFile") and trim is None:
                shot = {**shot, "comparisonOffFile": str((manifest_dir / shot["comparisonOffFile"]).resolve())}
            dur = render_shot_with_overlays(ffmpeg, shot, src, seg_out, work, w, h, fps, args.bilingual, trim)
            segments.append(seg_out)
            total_sec += dur

        outro_out = work / "seg_99_outro.mp4"
        total_sec += render_minimalist_outro(
            ffmpeg, outro_out, work, w, h, fps, args.outro_sub, args.outro_foot, args.outro_duration
        )
        segments.append(outro_out)

        concat_list = work / "concat.txt"
        concat_list.write_text(
            "\n".join(f"file '{p.as_posix()}'" for p in segments) + "\n",
            encoding="utf-8",
        )
        video_only = work / "master_video.mp4"
        subprocess.run(
            [ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-f", "concat", "-safe", "0", "-i", str(concat_list), "-c", "copy", str(video_only)],
            check=True,
        )

        if args.bgm:
            bgm_path = Path(args.bgm).resolve()
            fade_out_start = max(0.0, total_sec - 3.8)
            subprocess.run(
                [
                    ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
                    "-i", str(video_only),
                    "-ss", f"{args.bgm_start:.3f}",
                    "-t", f"{total_sec:.3f}",
                    "-i", str(bgm_path),
                    "-map", "0:v:0", "-map", "1:a:0",
                    "-c:v", "copy",
                    "-c:a", "aac", "-b:a", "320k",
                    "-af", f"volume={args.bgm_volume},afade=t=in:st=0:d=0.60,afade=t=out:st={fade_out_start:.2f}:d=3.80",
                    "-movflags", "+faststart",
                    str(out_path),
                ],
                check=True,
            )
        else:
            shutil.copy2(video_only, out_path)

    print(f"TRAILER_ASSEMBLED: {out_path} ({total_sec:.1f}s, {w}x{h}@{fps}fps)")


if __name__ == "__main__":
    main()
