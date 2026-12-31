#!/usr/bin/env python3
"""Generate deterministic, Play Store-compliant 24-bit opaque RGB PNG packs for WatchTalk.

Outputs:
  store-assets/wear/
    icon-512.png                    (512x512 RGB, zero alpha, emblem inside 84-86% safe zone)
    feature-graphic-1024x500.png    (1024x500 RGB)
    01_active_call.png              (512x512 bezel-free OLED UI)
    02_pending_approval.png         (512x512 bezel-free OLED UI)
    03_voicemail_player.png         (512x512 bezel-free OLED UI)
    04_eluvix_tile.png              (512x512 bezel-free OLED UI matching tile_preview_eluvix.xml)
  store-assets/phone/
    icon-512.png                    (512x512 RGB matching ic_eluvix.xml)
    feature-graphic-1024x500.png    (1024x500 RGB)
    01_companion_home.png           (1080x1920 RGB)
    02_watch_pair_handoff.png       (1080x1920 RGB)
    03_approvals_inbox.png          (1080x1920 RGB)
    04_voice_session.png            (1080x1920 RGB)
"""

from __future__ import annotations

import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
WEAR_DIR = ROOT / "store-assets" / "wear"
PHONE_DIR = ROOT / "store-assets" / "phone"

FONT = "DejaVu Sans, Inter, sans-serif"


def render_svg_to_rgb_png(svg: str, out_path: Path, width: int, height: int) -> None:
    out_path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as td:
        svg_file = Path(td) / "in.svg"
        tmp_png = Path(td) / "raw.png"
        svg_file.write_text(svg, encoding="utf-8")
        subprocess.run(
            ["rsvg-convert", "-w", str(width), "-h", str(height), "-o", str(tmp_png), str(svg_file)],
            check=True,
        )
        subprocess.run(
            [
                "magick",
                str(tmp_png),
                "-background",
                "#000000",
                "-alpha",
                "remove",
                "-alpha",
                "off",
                "-colorspace",
                "sRGB",
                "-define",
                "png:color-type=2",
                f"PNG24:{out_path}",
            ],
            check=True,
        )


def wear_icon_svg() -> str:
    # Shield + microphone emblem strictly inside 84-86% safe zone (pixels 40..472)
    return f"""<svg xmlns="http://www.w3.org/2000/svg" width="512" height="512" viewBox="0 0 512 512">
  <rect width="512" height="512" fill="#000000"/>
  <defs>
    <radialGradient id="g" cx="50%" cy="46%" r="44%">
      <stop offset="0%" stop-color="#34C759" stop-opacity="0.28"/>
      <stop offset="100%" stop-color="#000000" stop-opacity="0"/>
    </radialGradient>
  </defs>
  <circle cx="256" cy="256" r="204" fill="url(#g)"/>
  <circle cx="256" cy="256" r="196" fill="none" stroke="#34C759" stroke-width="6" stroke-opacity="0.45"/>
  <!-- Shield contour inside 40..472 -->
  <path d="M256 78 L398 134 V252 C398 338 336 402 256 434 C176 402 114 338 114 252 V134 Z"
        fill="#0B140E" stroke="#34C759" stroke-width="10" stroke-linejoin="round"/>
  <!-- ic_watchtalk microphone silhouette scaled inside shield -->
  <g transform="translate(154, 144) scale(8.5)">
    <path fill="#FFFFFF" d="M12,14c1.66,0 3,-1.34 3,-3V5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v6C9,12.66 10.34,14 12,14zM17.3,11c0,3 -2.54,5.1 -5.3,5.1S6.7,14 6.7,11H5c0,3.41 2.72,6.23 6,6.72V21h2v-3.28c3.28,-0.48 6,-3.3 6,-6.72H17.3z"/>
  </g>
</svg>"""


def wear_feature_svg() -> str:
    return f"""<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="500" viewBox="0 0 1024 500">
  <rect width="1024" height="500" fill="#000000"/>
  <defs>
    <radialGradient id="fg" cx="22%" cy="50%" r="55%">
      <stop offset="0%" stop-color="#34C759" stop-opacity="0.22"/>
      <stop offset="100%" stop-color="#000000" stop-opacity="0"/>
    </radialGradient>
  </defs>
  <rect width="1024" height="500" fill="url(#fg)"/>
  <g stroke="#34C759" stroke-opacity="0.10" stroke-width="1">
    <line x1="0" y1="100" x2="1024" y2="100"/>
    <line x1="0" y1="250" x2="1024" y2="250"/>
    <line x1="0" y1="400" x2="1024" y2="400"/>
  </g>
  <!-- Left emblem -->
  <circle cx="215" cy="250" r="128" fill="#08120B" stroke="#34C759" stroke-width="6"/>
  <path d="M215 152 L302 186 V254 C302 304 264 342 215 360 C166 342 128 304 128 254 V186 Z"
        fill="#0D1F13" stroke="#34C759" stroke-width="6" stroke-linejoin="round"/>
  <g transform="translate(155, 186) scale(5.0)">
    <path fill="#FFFFFF" d="M12,14c1.66,0 3,-1.34 3,-3V5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v6C9,12.66 10.34,14 12,14zM17.3,11c0,3 -2.54,5.1 -5.3,5.1S6.7,14 6.7,11H5c0,3.41 2.72,6.23 6,6.72V21h2v-3.28c3.28,-0.48 6,-3.3 6,-6.72H17.3z"/>
  </g>
  <!-- Text -->
  <text x="390" y="218" fill="#FFFFFF" font-family="{FONT}" font-size="68" font-weight="700">WatchTalk</text>
  <text x="392" y="274" fill="#34C759" font-family="{FONT}" font-size="30" font-weight="600">Sovereign Opus Voice for Wear OS</text>
  <text x="392" y="324" fill="#A1A1AA" font-family="{FONT}" font-size="22">Live audio streaming · On-wrist approvals · Voicemail playback</text>
  <!-- Waveform accent -->
  <g transform="translate(392, 358)" fill="#34C759">
    <rect x="0" y="14" width="6" height="16" rx="3" opacity="0.5"/>
    <rect x="14" y="6" width="6" height="32" rx="3" opacity="0.7"/>
    <rect x="28" y="0" width="6" height="44" rx="3"/>
    <rect x="42" y="10" width="6" height="24" rx="3" opacity="0.8"/>
    <rect x="56" y="4" width="6" height="36" rx="3"/>
    <rect x="70" y="12" width="6" height="20" rx="3" opacity="0.65"/>
    <rect x="84" y="16" width="6" height="12" rx="3" opacity="0.45"/>
  </g>
</svg>"""


def wear_active_call_svg() -> str:
    return f"""<svg xmlns="http://www.w3.org/2000/svg" width="512" height="512" viewBox="0 0 512 512">
  <rect width="512" height="512" fill="#000000"/>
  <circle cx="256" cy="256" r="244" fill="#000000" stroke="#34C759" stroke-width="3" stroke-opacity="0.3"/>
  <text x="256" y="96" text-anchor="middle" fill="#34C759" font-family="{FONT}" font-size="26" font-weight="600">● LIVE OPUS</text>
  <text x="256" y="164" text-anchor="middle" fill="#FFFFFF" font-family="{FONT}" font-size="68" font-weight="700">00:14</text>
  <text x="256" y="206" text-anchor="middle" fill="#A1A1AA" font-family="{FONT}" font-size="24">16 kHz · Full Duplex</text>
  <!-- Waveform -->
  <g transform="translate(148, 232)" fill="#34C759">
    <rect x="0" y="24" width="12" height="32" rx="6" opacity="0.5"/>
    <rect x="24" y="12" width="12" height="56" rx="6" opacity="0.78"/>
    <rect x="48" y="4" width="12" height="72" rx="6"/>
    <rect x="72" y="18" width="12" height="44" rx="6" opacity="0.88"/>
    <rect x="96" y="0" width="12" height="80" rx="6"/>
    <rect x="120" y="14" width="12" height="52" rx="6" opacity="0.82"/>
    <rect x="144" y="6" width="12" height="68" rx="6"/>
    <rect x="168" y="20" width="12" height="40" rx="6" opacity="0.7"/>
    <rect x="192" y="28" width="12" height="24" rx="6" opacity="0.45"/>
  </g>
  <!-- >=48dp Mute & End controls -->
  <rect x="90" y="346" width="152" height="88" rx="44" fill="#1C1C1E" stroke="#3A3A3C" stroke-width="2"/>
  <text x="166" y="399" text-anchor="middle" fill="#FFFFFF" font-family="{FONT}" font-size="28" font-weight="600">Mute</text>
  <rect x="270" y="346" width="152" height="88" rx="44" fill="#FF3B30"/>
  <text x="346" y="399" text-anchor="middle" fill="#FFFFFF" font-family="{FONT}" font-size="28" font-weight="700">End</text>
</svg>"""


def wear_pending_approval_svg() -> str:
    return f"""<svg xmlns="http://www.w3.org/2000/svg" width="512" height="512" viewBox="0 0 512 512">
  <rect width="512" height="512" fill="#000000"/>
  <circle cx="256" cy="256" r="244" fill="#000000" stroke="#FF9500" stroke-width="3" stroke-opacity="0.35"/>
  <text x="256" y="88" text-anchor="middle" fill="#FF9500" font-family="{FONT}" font-size="24" font-weight="700">PENDING APPROVAL</text>
  <text x="256" y="138" text-anchor="middle" fill="#FFFFFF" font-family="{FONT}" font-size="30" font-weight="700">Firewall Policy Check</text>
  <text x="256" y="176" text-anchor="middle" fill="#A1A1AA" font-family="{FONT}" font-size="22">Demo sandbox · 1 action</text>
  <!-- Vertically stacked full-width Approve & Reject cards -->
  <rect x="64" y="218" width="384" height="92" rx="46" fill="#34C759"/>
  <text x="256" y="275" text-anchor="middle" fill="#000000" font-family="{FONT}" font-size="34" font-weight="700">✓  Approve</text>
  <rect x="64" y="330" width="384" height="92" rx="46" fill="#FF3B30"/>
  <text x="256" y="387" text-anchor="middle" fill="#FFFFFF" font-family="{FONT}" font-size="34" font-weight="700">✕  Reject</text>
</svg>"""


def wear_voicemail_player_svg() -> str:
    return f"""<svg xmlns="http://www.w3.org/2000/svg" width="512" height="512" viewBox="0 0 512 512">
  <rect width="512" height="512" fill="#000000"/>
  <circle cx="256" cy="256" r="244" fill="#000000" stroke="#0EA5E9" stroke-width="3" stroke-opacity="0.3"/>
  <text x="256" y="90" text-anchor="middle" fill="#0EA5E9" font-family="{FONT}" font-size="24" font-weight="700">VOICEMAIL</text>
  <text x="256" y="136" text-anchor="middle" fill="#FFFFFF" font-family="{FONT}" font-size="28" font-weight="700">WatchTalk Demo</text>
  <rect x="64" y="160" width="384" height="122" rx="24" fill="#111827"/>
  <text x="256" y="206" text-anchor="middle" fill="#E5E7EB" font-family="{FONT}" font-size="21">“Welcome to WatchTalk for</text>
  <text x="256" y="236" text-anchor="middle" fill="#E5E7EB" font-family="{FONT}" font-size="21">Wear OS. Tap Play to test</text>
  <text x="256" y="266" text-anchor="middle" fill="#E5E7EB" font-family="{FONT}" font-size="21">on-wrist audio playback.”</text>
  <!-- 48dp playback bar -->
  <rect x="76" y="308" width="360" height="16" rx="8" fill="#27272A"/>
  <rect x="76" y="308" width="234" height="16" rx="8" fill="#34C759"/>
  <text x="256" y="356" text-anchor="middle" fill="#A1A1AA" font-family="{FONT}" font-size="22" font-weight="600">65% · 0:12</text>
  <rect x="136" y="376" width="240" height="72" rx="36" fill="#34C759"/>
  <text x="256" y="422" text-anchor="middle" fill="#000000" font-family="{FONT}" font-size="28" font-weight="700">▶  Play</text>
</svg>"""


def wear_eluvix_tile_svg() -> str:
    # Accurate 512x512 render matching tile_preview_eluvix.xml
    return f"""<svg xmlns="http://www.w3.org/2000/svg" width="512" height="512" viewBox="0 0 384 384">
  <rect width="384" height="384" fill="#000000"/>
  <circle cx="192" cy="192" r="182" fill="none" stroke="#34C759" stroke-width="4" stroke-opacity="0.35"/>
  <!-- Top row: shield dot + WatchTalk label -->
  <circle cx="132" cy="84" r="7" fill="#34C759"/>
  <text x="148" y="91" fill="#FFFFFF" font-family="{FONT}" font-size="20" font-weight="600" opacity="0.9">WatchTalk</text>
  <!-- Center Shield GREEN card -->
  <rect x="48" y="124" width="288" height="104" rx="22" fill="#34C759" fill-opacity="0.16"/>
  <path d="M88 152 L110 142 L132 152 L132 172 C132 188 122 200 110 206 C98 200 88 188 88 172 Z" fill="#34C759"/>
  <path d="M101 174 L108 181 L120 167" fill="none" stroke="#000000" stroke-width="4" stroke-linecap="round" stroke-linejoin="round"/>
  <text x="150" y="168" fill="#FFFFFF" font-family="{FONT}" font-size="26" font-weight="700">Shield GREEN</text>
  <text x="150" y="196" fill="#34C759" font-family="{FONT}" font-size="18" font-weight="600">Sandbox Ready</text>
  <!-- Pending approval pill -->
  <rect x="92" y="242" width="200" height="28" rx="14" fill="#FF9500" fill-opacity="0.24"/>
  <circle cx="110" cy="256" r="5" fill="#FF9500"/>
  <text x="122" y="262" fill="#FF9500" font-family="{FONT}" font-size="15" font-weight="700">1 Pending Approval</text>
  <!-- Bottom Talk pill -->
  <rect x="108" y="292" width="168" height="52" rx="26" fill="#34C759"/>
  <g transform="translate(136, 304) scale(1.15)">
    <path fill="#000000" d="M12,14c1.66,0 3,-1.34 3,-3V5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v6C9,12.66 10.34,14 12,14zM17.3,11c0,3 -2.54,5.1 -5.3,5.1S6.7,14 6.7,11H5c0,3.41 2.72,6.23 6,6.72V21h2v-3.28c3.28,-0.48 6,-3.3 6,-6.72H17.3z"/>
  </g>
  <text x="180" y="326" fill="#000000" font-family="{FONT}" font-size="24" font-weight="700">Talk</text>
</svg>"""


def phone_icon_svg() -> str:
    # Matches ic_eluvix.xml inside 86% safe zone on opaque #050811
    return """<svg xmlns="http://www.w3.org/2000/svg" width="512" height="512" viewBox="0 0 108 108">
  <rect width="108" height="108" fill="#050811"/>
  <path d="M54,18L84,36L84,72L54,90L24,72L24,36Z" fill="none" stroke="#0EA5E9" stroke-width="4" stroke-linejoin="round"/>
  <path d="M54,36L68,54L54,72L40,54Z" fill="#10B981"/>
</svg>"""


def phone_feature_svg() -> str:
    return f"""<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="500" viewBox="0 0 1024 500">
  <rect width="1024" height="500" fill="#050811"/>
  <defs>
    <radialGradient id="pg" cx="20%" cy="50%" r="55%">
      <stop offset="0%" stop-color="#0EA5E9" stop-opacity="0.22"/>
      <stop offset="100%" stop-color="#050811" stop-opacity="0"/>
    </radialGradient>
  </defs>
  <rect width="1024" height="500" fill="url(#pg)"/>
  <g transform="translate(86, 118) scale(2.45)">
    <path d="M54,18L84,36L84,72L54,90L24,72L24,36Z" fill="none" stroke="#0EA5E9" stroke-width="4.5" stroke-linejoin="round"/>
    <path d="M54,36L68,54L54,72L40,54Z" fill="#10B981"/>
  </g>
  <text x="382" y="218" fill="#FFFFFF" font-family="{FONT}" font-size="60" font-weight="700">WatchTalk Companion</text>
  <text x="384" y="276" fill="#10B981" font-family="{FONT}" font-size="30" font-weight="600">Android Companion for Wear OS</text>
  <text x="384" y="328" fill="#94A3B8" font-family="{FONT}" font-size="22">Pair your watch · Manage approvals · Voice sessions</text>
</svg>"""


def phone_screen_svg(badge: str, title: str, subtitle: str, cards: list[tuple[str, str, str]]) -> str:
    card_svgs = []
    y = 420
    for heading, detail, accent in cards:
        card_svgs.append(
            f'<rect x="72" y="{y}" width="936" height="220" rx="36" fill="#0F172A" stroke="{accent}" stroke-width="3" stroke-opacity="0.45"/>'
            f'<circle cx="136" cy="{y + 78}" r="16" fill="{accent}"/>'
            f'<text x="176" y="{y + 90}" fill="#FFFFFF" font-family="{FONT}" font-size="40" font-weight="700">{heading}</text>'
            f'<text x="176" y="{y + 150}" fill="#94A3B8" font-family="{FONT}" font-size="30">{detail}</text>'
        )
        y += 264
    return f"""<svg xmlns="http://www.w3.org/2000/svg" width="1080" height="1920" viewBox="0 0 1080 1920">
  <rect width="1080" height="1920" fill="#050811"/>
  <rect x="72" y="130" width="320" height="60" rx="30" fill="#0EA5E9" fill-opacity="0.18"/>
  <text x="232" y="170" text-anchor="middle" fill="#38BDF8" font-family="{FONT}" font-size="26" font-weight="700">{badge}</text>
  <text x="72" y="274" fill="#FFFFFF" font-family="{FONT}" font-size="68" font-weight="700">{title}</text>
  <text x="72" y="340" fill="#94A3B8" font-family="{FONT}" font-size="34">{subtitle}</text>
  {''.join(card_svgs)}
  <rect x="72" y="1640" width="936" height="128" rx="64" fill="#10B981"/>
  <text x="540" y="1719" text-anchor="middle" fill="#050811" font-family="{FONT}" font-size="42" font-weight="700">Ready on Wear OS &amp; Android</text>
</svg>"""


def main() -> None:
    # Wear OS pack
    render_svg_to_rgb_png(wear_icon_svg(), WEAR_DIR / "icon-512.png", 512, 512)
    render_svg_to_rgb_png(wear_feature_svg(), WEAR_DIR / "feature-graphic-1024x500.png", 1024, 500)
    render_svg_to_rgb_png(wear_active_call_svg(), WEAR_DIR / "01_active_call.png", 512, 512)
    render_svg_to_rgb_png(wear_pending_approval_svg(), WEAR_DIR / "02_pending_approval.png", 512, 512)
    render_svg_to_rgb_png(wear_voicemail_player_svg(), WEAR_DIR / "03_voicemail_player.png", 512, 512)
    render_svg_to_rgb_png(wear_eluvix_tile_svg(), WEAR_DIR / "04_eluvix_tile.png", 512, 512)

    # Phone companion pack
    render_svg_to_rgb_png(phone_icon_svg(), PHONE_DIR / "icon-512.png", 512, 512)
    render_svg_to_rgb_png(phone_feature_svg(), PHONE_DIR / "feature-graphic-1024x500.png", 1024, 500)
    render_svg_to_rgb_png(
        phone_screen_svg(
            "COMPANION HOME",
            "WatchTalk",
            "Sovereign voice &amp; approvals bridge",
            [
                ("Shield Status: GREEN", "All voice channels encrypted and ready", "#10B981"),
                ("1 Pending Approval", "Tap to review on watch or phone", "#F59E0B"),
                ("Wear OS Connected", "Instant Data Layer sync active", "#0EA5E9"),
                ("Voicemail Inbox", "1 sample message ready to play", "#8B5CF6"),
            ],
        ),
        PHONE_DIR / "01_companion_home.png",
        1080,
        1920,
    )
    render_svg_to_rgb_png(
        phone_screen_svg(
            "WATCH PAIRING",
            "Pair Your Watch",
            "One-tap Wear OS credential handoff",
            [
                ("Enter Pairing Code", "Reusable reviewer sandbox supported", "#0EA5E9"),
                ("Encrypted Key Exchange", "Zero-trust bearer token provisioning", "#10B981"),
                ("Instant Tile Sync", "Live shield &amp; pending count on wrist", "#F59E0B"),
            ],
        ),
        PHONE_DIR / "02_watch_pair_handoff.png",
        1080,
        1920,
    )
    render_svg_to_rgb_png(
        phone_screen_svg(
            "APPROVALS INBOX",
            "Pending Actions",
            "Approve or reject with one tap",
            [
                ("Firewall Policy Check", "Demo sandbox · Voice approvable", "#F59E0B"),
                ("Read-Only Audit Snapshot", "Completed · Verified green", "#10B981"),
                ("Session Guardrails", "All decisions logged locally", "#0EA5E9"),
            ],
        ),
        PHONE_DIR / "03_approvals_inbox.png",
        1080,
        1920,
    )
    render_svg_to_rgb_png(
        phone_screen_svg(
            "VOICE SESSION",
            "Live Opus Audio",
            "16 kHz full-duplex streaming",
            [
                ("Active Call · 00:14", "Low-latency native libopus pipeline", "#10B981"),
                ("Mute &amp; End Controls", "Large touch targets for accessibility", "#0EA5E9"),
                ("Sandbox Echo Mode", "Isolated demo session for review", "#8B5CF6"),
            ],
        ),
        PHONE_DIR / "04_voice_session.png",
        1080,
        1920,
    )
    print("Generated WatchTalk store assets in", WEAR_DIR, "and", PHONE_DIR)


if __name__ == "__main__":
    main()
