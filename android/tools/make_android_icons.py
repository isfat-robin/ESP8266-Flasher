"""Generate Android launcher icons (legacy + adaptive foreground) without external assets."""
from PIL import Image, ImageDraw

ROOT = r"C:\Users\ferdo\OneDrive\Desktop\WEB Server\ESP8266-Flasher-Android\res"

LEGACY = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
FOREGROUND = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}
SS = 4  # supersampling factor


def lerp(a, b, t):
    return tuple(round(a[i] + (b[i] - a[i]) * t) for i in range(3))


def diagonal_gradient(size, c1, c2):
    img = Image.new("RGBA", (size, size))
    px = img.load()
    for y in range(size):
        for x in range(size):
            t = (x + y) / max(1, 2 * (size - 1))
            px[x, y] = lerp(c1, c2, t) + (255,)
    return img


def draw_chip(draw, cx, cy, chip, s):
    """Draw the dark MCU chip with gold pins and a yellow lightning bolt."""
    x0, y0 = cx - chip / 2, cy - chip / 2
    x1, y1 = cx + chip / 2, cy + chip / 2
    radius = chip * 0.20

    # Pins: 3 per side, peeking out of the chip body.
    pin_len = chip * 0.11
    pin_w = chip * 0.065
    pin_gap = chip * 0.22
    overlap = chip * 0.03
    pin_color = (250, 204, 21, 255)
    for k in (-1, 0, 1):
        off = k * pin_gap
        # left / right
        draw.rounded_rectangle([x0 - pin_len, cy + off - pin_w / 2, x0 + overlap, cy + off + pin_w / 2],
                               radius=pin_w / 2, fill=pin_color)
        draw.rounded_rectangle([x1 - overlap, cy + off - pin_w / 2, x1 + pin_len, cy + off + pin_w / 2],
                               radius=pin_w / 2, fill=pin_color)
        # top / bottom
        draw.rounded_rectangle([cx + off - pin_w / 2, y0 - pin_len, cx + off + pin_w / 2, y0 + overlap],
                               radius=pin_w / 2, fill=pin_color)
        draw.rounded_rectangle([cx + off - pin_w / 2, y1 - overlap, cx + off + pin_w / 2, y1 + pin_len],
                               radius=pin_w / 2, fill=pin_color)

    # Chip body with a subtle inner highlight border.
    draw.rounded_rectangle([x0, y0, x1, y1], radius=radius, fill=(15, 27, 45, 255))
    inset = chip * 0.045
    draw.rounded_rectangle([x0 + inset, y0 + inset, x1 - inset, y1 - inset],
                           radius=radius * 0.82, outline=(45, 72, 110, 255),
                           width=max(1, round(chip * 0.018)))

    # Lightning bolt (normalized to the chip box).
    pts = [(0.60, 0.13), (0.27, 0.56), (0.47, 0.56), (0.38, 0.88), (0.75, 0.43), (0.54, 0.43)]
    poly = [(x0 + px * chip, y0 + py * chip) for px, py in pts]
    draw.polygon(poly, fill=(253, 224, 71, 255))
    # tiny bright core highlight
    core = [(x0 + 0.585 * chip, y0 + 0.20 * chip), (x0 + 0.38 * chip, y0 + 0.50 * chip),
            (x0 + 0.475 * chip, y0 + 0.50 * chip), (x0 + 0.43 * chip, y0 + 0.68 * chip)]
    draw.polygon(core, fill=(254, 240, 138, 255))


def make_legacy(size):
    n = size * SS
    img = Image.new("RGBA", (n, n), (0, 0, 0, 0))
    # Blue diagonal gradient inside a rounded square.
    grad = diagonal_gradient(n, (59, 130, 246), (29, 78, 216))
    mask = Image.new("L", (n, n), 0)
    md = ImageDraw.Draw(mask)
    margin = round(n * 0.02)
    md.rounded_rectangle([margin, margin, n - margin, n - margin], radius=round(n * 0.22), fill=255)
    img.paste(grad, (0, 0), mask)
    draw = ImageDraw.Draw(img)
    # Soft top highlight arc
    draw.rounded_rectangle([margin, margin, n - margin, n - margin], radius=round(n * 0.22),
                           outline=(147, 197, 253, 110), width=max(1, round(n * 0.012)))
    draw_chip(draw, n / 2, n / 2, n * 0.46, n)
    return img.resize((size, size), Image.LANCZOS)


def make_foreground(size):
    n = size * SS
    img = Image.new("RGBA", (n, n), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)
    # Adaptive safe zone: keep the whole chip inside the central ~62% of the canvas.
    draw_chip(draw, n / 2, n / 2, n * 0.40, n)
    return img.resize((size, size), Image.LANCZOS)


def main():
    for density, size in LEGACY.items():
        folder = f"{ROOT}\\mipmap-{density}"
        import os
        os.makedirs(folder, exist_ok=True)
        legacy = make_legacy(size)
        legacy.save(f"{folder}\\ic_launcher.png")
        # Separate copy for in-app use: @mipmap/ic_launcher resolves to the adaptive
        # XML on API 26+, while the header logo wants the rounded PNG everywhere.
        legacy.save(f"{folder}\\ic_launcher_legacy.png")
        print("legacy", density, size)
    for density, size in FOREGROUND.items():
        folder = f"{ROOT}\\mipmap-{density}"
        import os
        os.makedirs(folder, exist_ok=True)
        make_foreground(size).save(f"{folder}\\ic_launcher_fg.png")
        print("foreground", density, size)


if __name__ == "__main__":
    main()
