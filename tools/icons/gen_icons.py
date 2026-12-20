#!/usr/bin/env python3
# tvQaGPL — генератор оригинальной векторной иконки (GPL-3.0).
# Рисует SVG (для просмотра/дизайна) и тот же рисунок кладёт в
# VectorDrawable (res/drawable/ic_app.xml), на который ссылается манифест.
# Запуск из корня репозитория:  python tools/icons/gen_icons.py
import os

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DRAWABLE = os.path.join(ROOT, "app", "src", "main", "res", "drawable")
SVG_OUT = os.path.join(ROOT, "tools", "icons", "ic_app.svg")

# Дизайн: тёмная скруглённая плашка, крестовина D-pad из четырёх лепестков
# и центральная круглая кнопка OK. Полностью оригинальная геометрия.
BG = "#2E2844"      # плашка
PETAL = "#CFC8F2"   # стрелки
CENTER = "#7C6FE0"  # кнопка OK

# Крестовина: четыре лепестка-капли вокруг центра (108x108, центр 54,54).
PETAL_PATHS = [
    # верх
    "M54,14 C58,26 62,32 68,36 L54,44 L40,36 C46,32 50,26 54,14 Z",
    # низ
    "M54,94 C58,82 62,76 68,72 L54,64 L40,72 C46,76 50,82 54,94 Z",
    # лево
    "M14,54 C26,50 32,46 36,40 L44,54 L36,68 C32,62 26,58 14,54 Z",
    # право
    "M94,54 C82,50 76,46 72,40 L64,54 L72,68 C76,62 82,58 94,54 Z",
]
CENTER_PATH = "M54,42 a12,12 0 1,0 0.001,0 Z"
BG_PATH = "M26,4 H82 Q104,4 104,26 V82 Q104,104 82,104 H26 Q4,104 4,82 V26 Q4,4 26,4 Z"


def vector_drawable() -> str:
    petals = "\n".join(
        f'    <path android:pathData="{p}" android:fillColor="{PETAL}"/>'
        for p in PETAL_PATHS
    )
    return f"""<!-- Сгенерировано tools/icons/gen_icons.py — не править руками. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:pathData="{BG_PATH}" android:fillColor="{BG}"/>
{petals}
    <path android:pathData="{CENTER_PATH}" android:fillColor="{CENTER}"/>
</vector>
"""


def svg() -> str:
    petals = "\n".join(
        f'  <path d="{p}" fill="{PETAL}"/>' for p in PETAL_PATHS
    )
    return f"""<svg xmlns="http://www.w3.org/2000/svg" width="108" height="108" viewBox="0 0 108 108">
  <rect x="4" y="4" width="100" height="100" rx="22" fill="{BG}"/>
{petals}
  <circle cx="54" cy="54" r="12" fill="{CENTER}"/>
</svg>
"""


def main() -> None:
    os.makedirs(DRAWABLE, exist_ok=True)
    with open(os.path.join(DRAWABLE, "ic_app.xml"), "w", encoding="utf-8", newline="\n") as f:
        f.write(vector_drawable())
    with open(SVG_OUT, "w", encoding="utf-8", newline="\n") as f:
        f.write(svg())
    print("written:", os.path.relpath(os.path.join(DRAWABLE, "ic_app.xml"), ROOT))
    print("written:", os.path.relpath(SVG_OUT, ROOT))


if __name__ == "__main__":
    main()
