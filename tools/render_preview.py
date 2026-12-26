"""Draws ASCII frames written by DefaultWelcomeTest as phone-sized PNGs, the way the phone draws them.

    python tools/render_preview.py app/build/welcome-preview [--size 1080x2400]

Writes a PNG next to each frame-XX.txt, plus contact-sheet.png with all of them side by side.
"""
import argparse
import os
from pathlib import Path

os.environ.setdefault("PYGAME_HIDE_SUPPORT_PROMPT", "1")
import pygame  # noqa: E402


def render(lines: list[str], width: int, height: int) -> pygame.Surface:
    rows, cols = len(lines), max(len(line) for line in lines)
    cell_w, cell_h = width / cols, height / rows
    font = pygame.font.SysFont("consolas,courier,monospace", 10, bold=True)
    font = pygame.font.SysFont("consolas,courier,monospace", max(4, round(10 * cell_w / font.size("@")[0])), bold=True)
    glyphs = {}
    surface = pygame.Surface((width, height))
    surface.fill((5, 5, 5))
    for r, line in enumerate(lines):
        for c, ch in enumerate(line):
            if ch != " ":
                glyph = glyphs.get(ch) or glyphs.setdefault(ch, font.render(ch, True, (240, 240, 240)))
                surface.blit(glyph, (int(c * cell_w), int(r * cell_h)))
    return surface


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("folder", type=Path)
    parser.add_argument("--size", default="1080x2400")
    args = parser.parse_args()
    width, height = (int(n) for n in args.size.split("x"))
    pygame.init()
    frames = sorted(args.folder.glob("frame-*.txt"))
    thumbs = []
    for path in frames:
        image = render(path.read_text(encoding="utf-8").splitlines(), width, height)
        pygame.image.save(image, str(path.with_suffix(".png")))
        thumbs.append(pygame.transform.smoothscale(image, (width // 4, height // 4)))
    sheet = pygame.Surface((len(thumbs) * (width // 4 + 12), height // 4))
    sheet.fill((40, 40, 40))
    for i, thumb in enumerate(thumbs):
        sheet.blit(thumb, (i * (width // 4 + 12), 0))
    pygame.image.save(sheet, str(args.folder / "contact-sheet.png"))
    print(f"{len(frames)} frames -> {args.folder}")


if __name__ == "__main__":
    main()
