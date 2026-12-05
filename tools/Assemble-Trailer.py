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
      00:05.5 - 00:14.5  00:09.0 vacuum -> 00:10.0 +20dB Drop (Live RT OFF -> ON)
      00:14.5 - 00:45.0  Core RTXPT feature showcase (Penumbra, Water, Caustics, Rain Specular, Dynamic Lights)
      00:45.0 - 00:53.5  DLSS 2x flight -> 00:48.0 drum cut -> live Gaussian-blurred Experimental Preview matrix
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
        if weight == "bold":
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
        pw, ph = measure_tracked_text(draw, pill_text, f_pill, track)
        pad_x, pad_y = sh * 0.022, sh * 0.011
        box_w, box_h = pw + pad_x * 2, ph + pad_y * 2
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
            img, (bx + pad_x, by + pad_y * 0.85), pill_text, f_pill,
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


def make_experimental_spec_overlay(w: int, h: int, bilingual: bool = False) -> Image.Image:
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
        ("STATUS", ["Experimental WIP", "DLSS 2x Frame Gen", "Windows x64 RTX"]),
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

    cmd = [ffmpeg, "-y"]
    if is_rgba:
        cmd += ["-f", "rawvideo", "-pixel_format", "rgba", "-video_size", f"{w}x{h}", "-framerate", str(fps), "-i", str(src_path)]
    elif realtime_trim is not None:
        t0, t1 = realtime_trim
        cmd += ["-ss", f"{t0:.3f}", "-t", f"{max(0.5, t1 - t0):.3f}", "-i", str(src_path)]
    else:
        cmd += ["-i", str(src_path)]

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
        # Stay completely clean during RT OFF -> Menu -> 00:10.0 Drop click, then reveal label at t=5.1s (video 00:10.6)
        p_ed = work_dir / f"{sid}_editorial.png"
        make_editorial_right_overlay(w, h, kicker_en, title_en, title_zh, bilingual=bilingual).save(p_ed)
        overlays.append((p_ed, 5.10, max(6.2, dur - 0.45)))
    elif sid == "08_realtime_dlss_and_outro_glide":
        # 0.0-3.0s (video 45.0-48.0s): DLSS 2x label; 3.0-8.5s (video 48.0-53.5s): live Gaussian-blur Experimental Card
        p_dlss = work_dir / f"{sid}_dlss.png"
        p_spec = work_dir / f"{sid}_spec.png"
        make_editorial_right_overlay(w, h, kicker_en, title_en, title_zh, bilingual=bilingual).save(p_dlss)
        make_experimental_spec_overlay(w, h, bilingual=bilingual).save(p_spec)
        overlays.append((p_dlss, 0.25, 2.85))
        overlays.append((p_spec, 3.25, max(4.5, dur - 1.15)))
    elif title_en or kicker_en:
        p_ed = work_dir / f"{sid}_editorial.png"
        make_editorial_right_overlay(w, h, kicker_en, title_en, title_zh, bilingual=bilingual).save(p_ed)
        overlays.append((p_ed, 0.40, max(1.8, dur - 0.45)))

    for ov_path, _, _ in overlays:
        cmd += ["-loop", "1", "-t", f"{dur:.3f}", "-i", str(ov_path)]

    filters: list[str] = []
    # Subtle cinema polish: crisp lanczos scaling + whisper-gentle optical vignette (PI/5.2)
    prep = f"scale={w}:{h}:flags=lanczos,fps={fps},vignette=PI/5.2:eval=init,format=rgba"
    if is_rgba:
        prep = "vflip," + prep
    filters.append(f"[0:v]{prep}[v0]")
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

    for idx, (_, t_in, t_out) in enumerate(overlays, start=1):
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

    cmd += [
        "-filter_complex", ";".join(filters),
        "-map", "[vout]",
        "-t", f"{dur:.3f}",
        "-c:v", "libx264", "-preset", "medium", "-crf", "14", "-pix_fmt", "yuv420p",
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
        "[bg][brand]overlay=0:0:shortest=1,format=yuv420p[vout]",
    ]
    cmd = [
        ffmpeg, "-y",
        "-f", "lavfi", "-i", f"color=c=black:s={w}x{h}:r={fps}:d={duration:.2f}",
        "-loop", "1", "-t", f"{duration:.2f}", "-i", str(p_brand),
        "-filter_complex", ";".join(filters),
        "-map", "[vout]",
        "-t", f"{duration:.2f}",
        "-c:v", "libx264", "-preset", "medium", "-crf", "14", "-pix_fmt", "yuv420p",
        str(dst_path),
    ]
    subprocess.run(cmd, check=True)
    return duration


def main() -> None:
    parser = argparse.ArgumentParser(description="Assemble 60s MCVulkanRT Experimental RTXPT Trailer.")
    parser.add_argument("--manifest", required=True, help="Path to trailer-manifest.json")
    parser.add_argument("--output", required=True, help="Output master MP4 path")
    parser.add_argument("--realtime-capture", default=None, help="Single OBS/FFmpeg capture MP4 (for realtime mode)")
    parser.add_argument("--bgm", default=None, help="Background music audio file (MP3/WAV/FLAC)")
    parser.add_argument("--bgm-start", type=float, default=82.0, help="Audio start offset in seconds (default 82.0 for Crystal Skies)")
    parser.add_argument("--bilingual", action="store_true", help="Include understated Chinese bilingual captions")
    parser.add_argument("--outro-sub", default="EXPERIMENTAL RTXPT · REAL-TIME RAY TRACING", help="Outro subtitle")
    parser.add_argument("--outro-foot", default="Minecraft 26.2 Fabric · Work in Progress", help="Outro footer line")
    parser.add_argument("--outro-duration", type=float, default=6.5, help="Pure-black outro duration in seconds")
    parser.add_argument("--ffmpeg", default=None, help="Explicit path to ffmpeg executable")
    args = parser.parse_args()

    ffmpeg = find_ffmpeg(args.ffmpeg)
    manifest_path = Path(args.manifest).resolve()
    manifest_dir = manifest_path.parent
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    w = int(manifest["width"])
    h = int(manifest["height"])
    fps = int(manifest["fps"])
    shots = manifest["shots"]

    out_path = Path(args.output).resolve()
    out_path.parent.mkdir(parents=True, exist_ok=True)

    with tempfile.TemporaryDirectory(prefix="mcv_trailer_60s_") as tmp:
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
            [ffmpeg, "-y", "-f", "concat", "-safe", "0", "-i", str(concat_list), "-c", "copy", str(video_only)],
            check=True,
        )

        if args.bgm:
            bgm_path = Path(args.bgm).resolve()
            fade_out_start = max(0.0, total_sec - 3.8)
            subprocess.run(
                [
                    ffmpeg, "-y",
                    "-i", str(video_only),
                    "-ss", f"{args.bgm_start:.3f}",
                    "-t", f"{total_sec:.3f}",
                    "-i", str(bgm_path),
                    "-map", "0:v:0", "-map", "1:a:0",
                    "-c:v", "copy",
                    "-c:a", "aac", "-b:a", "320k",
                    "-af", f"afade=t=in:st=0:d=0.60,afade=t=out:st={fade_out_start:.2f}:d=3.80",
                    "-shortest",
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
