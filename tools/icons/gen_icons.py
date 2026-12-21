#!/usr/bin/env python3
# tvQaGPL — генератор оригинальной векторной иконки и глифов панели (GPL-3.0).
# Рисует SVG (для просмотра/дизайна) и те же рисунки кладёт в VectorDrawable
# (res/drawable/ic_app.xml, media_*.xml, panel_close.xml).
# Запуск из корня репозитория:  python tools/icons/gen_icons.py
import os

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DRAWABLE = os.path.join(ROOT, "app", "src", "main", "res", "drawable")
SVG_OUT = os.path.join(ROOT, "tools", "icons")

# Дизайн: тёмная скруглённая плашка, крестовина D-pad из четырёх лепестков
# и центральная круглая кнопка OK. Полностью оригинальная геометрия.
BG = "#2E2844"      # плашка
PETAL = "#CFC8F2"   # стрелки
CENTER = "#7C6FE0"  # кнопка OK

# Крестовина: четыре лепестка-капли вокруг центра (108x108, центр 54,54).
PETAL_PATHS = [
    "M54,14 C58,26 62,32 68,36 L54,44 L40,36 C46,32 50,26 54,14 Z",
    "M54,94 C58,82 62,76 68,72 L54,64 L40,72 C46,76 50,82 54,94 Z",
    "M14,54 C26,50 32,46 36,40 L44,54 L36,68 C32,62 26,58 14,54 Z",
    "M94,54 C82,50 76,46 72,40 L64,54 L72,68 C76,62 82,58 94,54 Z",
]
CENTER_PATH = "M54,42 a12,12 0 1,0 0.001,0 Z"
BG_PATH = "M26,4 H82 Q104,4 104,26 V82 Q104,104 82,104 H26 Q4,104 4,82 V26 Q4,4 26,4 Z"

# Глифы медиа-транспорта и «закрыть», оригинальная геометрия 24x24.
GLYPHS = {
    "media_prev": ["M6,5 H8 V19 H6 Z", "M20,5 L10,12 L20,19 Z"],
    "media_play": ["M7,4 L20,12 L7,20 Z"],
    "media_next": ["M16,5 H18 V19 H16 Z", "M4,5 L14,12 L4,19 Z"],
    "media_stop": ["M6,6 H18 V18 H6 Z"],
    "media_pause": ["M7,5 H10 V19 H7 Z", "M14,5 H17 V19 H14 Z"],
    "panel_close": ["M6,6 L18,18 L16.5,19.5 L4.5,7.5 Z",
                    "M18,6 L6,18 L4.5,16.5 L16.5,4.5 Z"],
}
GLYPH_FG = "#EDE9F7"


def vector_drawable() -> str:
    petals = "\n".join(
        f'    <path android:pathData="{p}" android:fillColor="{PETAL}"/>'
        for p in PETAL_PATHS
    )
    return ('<!-- Сгенерировано tools/icons/gen_icons.py — не править руками. -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:width="108dp"\n    android:height="108dp"\n'
            '    android:viewportWidth="108"\n    android:viewportHeight="108">\n'
            f'    <path android:pathData="{BG_PATH}" android:fillColor="{BG}"/>\n'
            f'{petals}\n'
            f'    <path android:pathData="{CENTER_PATH}" android:fillColor="{CENTER}"/>\n'
            '</vector>\n')


def glyph_vector(name: str) -> str:
    paths = "\n".join(
        f'    <path android:pathData="{p}" android:fillColor="{GLYPH_FG}"/>'
        for p in GLYPHS[name]
    )
    return ('<!-- Сгенерировано tools/icons/gen_icons.py — не править руками. -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:width="24dp"\n    android:height="24dp"\n'
            '    android:viewportWidth="24"\n    android:viewportHeight="24">\n'
            f'{paths}\n</vector>\n')


def svg_app() -> str:
    petals = "\n".join(f'  <path d="{p}" fill="{PETAL}"/>' for p in PETAL_PATHS)
    return ('<svg xmlns="http://www.w3.org/2000/svg" width="108" height="108" '
            'viewBox="0 0 108 108">\n'
            f'  <path d="{BG_PATH}" fill="{BG}"/>\n{petals}\n'
            f'  <path d="{CENTER_PATH}" fill="{CENTER}"/>\n</svg>\n')


def svg_glyph(name: str) -> str:
    paths = "\n".join(f'  <path d="{p}" fill="{GLYPH_FG}"/>' for p in GLYPHS[name])
    return ('<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" '
            f'viewBox="0 0 24 24">\n{paths}\n</svg>\n')


def main() -> None:
    os.makedirs(DRAWABLE, exist_ok=True)
    os.makedirs(SVG_OUT, exist_ok=True)
    with open(os.path.join(DRAWABLE, "ic_app.xml"), "w", encoding="utf-8") as f:
        f.write(vector_drawable())
    with open(os.path.join(SVG_OUT, "ic_app.svg"), "w", encoding="utf-8") as f:
        f.write(svg_app())
    for name in GLYPHS:
        with open(os.path.join(DRAWABLE, name + ".xml"), "w", encoding="utf-8") as f:
            f.write(glyph_vector(name))
        with open(os.path.join(SVG_OUT, name + ".svg"), "w", encoding="utf-8") as f:
            f.write(svg_glyph(name))
    print("ok: ic_app + %d glyphs" % len(GLYPHS))


if __name__ == "__main__":
    main()
