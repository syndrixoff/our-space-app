import argparse
import random
import sys

import cv2
import numpy as np
import numpy.typing as npt
import pygame

# --- Configuration ---
VIDEO_PATH = r"D:\Samp\eyes.mp4"  # Default path to your video file
COLS = 140  # Number of ASCII characters horizontally
CELL_W = 8  # Width of each character cell (pixels)
CELL_H = 12  # Height of each character cell (pixels)
FONT_SIZE = 12
FPS = 5100  # Window render rate (keeps intro animation smooth)
VIDEO_FPS = 10  # Video playback speed (lower = slower)
ROTATION = -90  # Orientation in degrees (0, 90, -90, 180)
INTRO_DURATION = 2.5  # Seconds for the scatter-to-eyes intro animation

# Dark-to-bright ASCII characters
ASCII_CHARS = " .:-=+*#%@"

ROTATION_CODES = {
    90: cv2.ROTATE_90_CLOCKWISE,
    -90: cv2.ROTATE_90_COUNTERCLOCKWISE,
    180: cv2.ROTATE_180,
}

AsciiGrid = npt.NDArray[np.int32]
Particle = tuple[int, int, int, int, int]


def parse_args() -> argparse.Namespace:
    """Parse command-line options for video input and playback settings."""
    parser = argparse.ArgumentParser(description="Play a video as ASCII art.")
    parser.add_argument(
        "video_path",
        nargs="?",
        default=VIDEO_PATH,
        help="Path to the input video file (default: %(default)s)",
    )
    parser.add_argument(
        "--cols",
        type=int,
        default=COLS,
        help="Number of ASCII characters horizontally (default: %(default)s)",
    )
    parser.add_argument(
        "--fps",
        type=int,
        default=FPS,
        help="Render frame rate (default: %(default)s)",
    )
    parser.add_argument(
        "--video-fps",
        type=float,
        default=VIDEO_FPS,
        help="Video playback frame rate; lower is slower (default: %(default)s)",
    )
    parser.add_argument(
        "--rotate",
        type=int,
        choices=[0, 90, -90, 180],
        default=ROTATION,
        help="Rotate video orientation in degrees (default: %(default)s)",
    )
    parser.add_argument(
        "--intro",
        type=float,
        default=INTRO_DURATION,
        help="Scatter-to-eyes intro duration in seconds (default: %(default)s)",
    )
    return parser.parse_args()


def load_video_frames(
    path: str,
    cols: int,
    rotate: int = 0,
) -> tuple[list[AsciiGrid], int]:
    """Load video frames, apply rotation, compute contrast range, and map to ASCII."""
    cap = cv2.VideoCapture(path)
    if not cap.isOpened():
        print(f"Error: Could not open video '{path}'")
        sys.exit(1)

    rotate_code = ROTATION_CODES.get(rotate)
    raw_frames: list[npt.NDArray[np.float32]] = []
    rows: int | None = None

    while True:
        ret, frame = cap.read()
        if not ret:
            break

        if rotate_code is not None:
            frame = cv2.rotate(frame, rotate_code)

        gray = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY)
        if rows is None:
            h, w = gray.shape
            # Adjust height for rectangular monospace character aspect ratio
            aspect_ratio = h / w
            rows = max(1, int(aspect_ratio * cols * (CELL_W / CELL_H)))

        small = cv2.resize(gray, (cols, rows), interpolation=cv2.INTER_AREA)
        raw_frames.append(small.astype(np.float32))

    cap.release()

    if not raw_frames or rows is None:
        print("Error: No frames found in video.")
        sys.exit(1)

    # Fixed contrast range for the whole video (prevents flickering)
    stack = np.stack(raw_frames, axis=0)
    lo, hi = np.percentile(stack, 5), np.percentile(stack, 95)
    if hi - lo < 1e-5:
        hi = lo + 1.0

    ascii_frames: list[AsciiGrid] = []
    num_chars = len(ASCII_CHARS) - 1

    for frame in raw_frames:
        normalized = np.clip((frame - lo) / (hi - lo), 0.0, 1.0)
        indices = (normalized * num_chars).astype(np.int32)
        ascii_frames.append(indices)

    return ascii_frames, rows


def create_intro_particles(
    first_frame: AsciiGrid,
    rows: int,
    cols: int,
    win_w: int,
    win_h: int,
) -> list[Particle]:
    """Generate randomized starting positions for the intro scatter animation."""
    particles: list[Particle] = []
    for r in range(rows):
        for c in range(cols):
            char_idx = int(first_frame[r, c])
            if char_idx == 0:  # Skip blank space characters
                continue
            target_x = c * CELL_W
            target_y = r * CELL_H
            start_x = random.randint(-50, win_w + 50)
            start_y = random.randint(-50, win_h + 50)
            particles.append((start_x, start_y, target_x, target_y, char_idx))
    return particles


def main() -> None:
    """Run the ASCII video player window."""
    args = parse_args()

    print("Loading and processing video frames...")
    ascii_frames, rows = load_video_frames(args.video_path, args.cols, args.rotate)
    win_w = args.cols * CELL_W
    win_h = rows * CELL_H

    pygame.init()
    screen = pygame.display.set_mode((win_w, win_h))
    pygame.display.set_caption("ASCII Eyes")
    clock = pygame.time.Clock()

    # Load a monospace font
    font = pygame.font.SysFont("consolas,courier,monospace", FONT_SIZE, bold=True)

    # Pre-render each ASCII character surface for fast drawing
    char_surfaces = [font.render(ch, True, (240, 240, 240)) for ch in ASCII_CHARS]

    particles = create_intro_particles(ascii_frames[0], rows, args.cols, win_w, win_h)

    running = True
    frame_idx = 0
    elapsed = 0.0
    video_timer = 0.0
    frame_duration = 1.0 / max(args.video_fps, 0.1)

    while running:
        dt = clock.tick(args.fps) / 1000.0
        elapsed += dt

        for event in pygame.event.get():
            if event.type == pygame.QUIT:
                running = False
            elif event.type == pygame.KEYDOWN and event.key == pygame.K_ESCAPE:
                running = False

        screen.fill((5, 5, 5))  # Near-black background

        if args.intro > 0 and elapsed < args.intro:
            # Ease-out cubic interpolation for the scatter-to-target intro
            t = min(elapsed / args.intro, 1.0)
            ease = 1 - (1 - t) ** 3

            for sx, sy, tx, ty, char_idx in particles:
                x = sx + (tx - sx) * ease
                y = sy + (ty - sy) * ease
                screen.blit(char_surfaces[char_idx], (int(x), int(y)))
        else:
            # Play the looping ASCII video
            grid = ascii_frames[frame_idx]
            for r in range(rows):
                y = r * CELL_H
                row_data = grid[r]
                for c in range(args.cols):
                    char_idx = int(row_data[c])
                    if char_idx > 0:
                        screen.blit(char_surfaces[char_idx], (c * CELL_W, y))

            video_timer += dt
            while video_timer >= frame_duration:
                video_timer -= frame_duration
                frame_idx = (frame_idx + 1) % len(ascii_frames)

        pygame.display.flip()

    pygame.quit()


if __name__ == "__main__":
    main()
#D:\couple-app\Samp\.venv\Scripts\python.exe d:\couple-app\Samp\ascii_eyes.py d:\couple-app\Samp\eyes.mp4