#!/usr/bin/env python3
# tvQaGPL — генератор оригинальных векторных глифов dock (GPL-3.0).
# dock_apps: ряд приложений; dock_close: крест; dock_grid: сетка-меню.
import os

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DRAWABLE = os.path.join(ROOT, "app", "src", "main", "res", "drawable")
SVG_OUT = os.path.join(ROOT, "tools", "icons")
FG = "#EDE9F7"

GLYPHS = {
    "dock_apps": ["M4,5 H10 V11 H4 Z", "M14,5 H20 V11 H14 Z",
                  "M4,13 H10 V19 H4 Z", "M14,13 H20 V19 H14 Z"],
    "dock_bottom": ["M3,4 H21 V16 H3 Z", "M8,18 H16 V20 H8 Z"],
}


def glyph_vector(name):
    paths = "\n".join(
        f'    <path android:pathData="{p}" android:fillColor="{FG}"/>'
        for p in GLYPHS[name])
    return ('<!-- Сгенерировано tools/icons/gen_dock.py — не править руками. -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:width="24dp"\n    android:height="24dp"\n'
            '    android:viewportWidth="24"\n    android:viewportHeight="24">\n'
            f'{paths}\n</vector>\n')


def svg_glyph(name):
    paths = "\n".join(f'  <path d="{p}" fill="{FG}"/>' for p in GLYPHS[name])
    return ('<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" '
            f'viewBox="0 0 24 24">\n{paths}\n</svg>\n')


def main():
    os.makedirs(DRAWABLE, exist_ok=True)
    os.makedirs(SVG_OUT, exist_ok=True)
    for name in GLYPHS:
        with open(os.path.join(DRAWABLE, name + ".xml"), "w", encoding="utf-8") as f:
            f.write(glyph_vector(name))
        with open(os.path.join(SVG_OUT, name + ".svg"), "w", encoding="utf-8") as f:
            f.write(svg_glyph(name))
    print("ok: %d dock glyphs" % len(GLYPHS))


if __name__ == "__main__":
    main()
