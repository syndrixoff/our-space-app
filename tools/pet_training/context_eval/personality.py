"""Generate synthetic, paired voice probes. No chat history or device access."""
import json
from pathlib import Path


def probes():
    asset = Path(__file__).resolve().parents[3] / "app/src/main/assets/pet/pet_prompt.json"
    config = json.loads(asset.read_text(encoding="utf-8"))
    for species in config["enums"]["species"]:
        for event in ("opened_app", "fed", "played", "hugged"):
            for axis, variants in [
                ("traits", (["playful"], ["loves_hugs"])),
                ("likes", (["mango"], ["kites"])),
            ]:
                for variant, value in enumerate(variants):
                    data = {
                        "pet": {"name": "Pip", "species": species, "stage": "kid"},
                        "state": {"hunger": 32, "happiness": 80, "energy": 81, "bond": 65},
                        "time": "morning", "streak": 7, "online": "you",
                        "names": {"you": "Sam", "partner": "Jo"},
                        "event": {"type": event, "by": "you"}, "recent": [],
                        "memory": {"days": 28, axis: value},
                    }
                    yield {
                        "pair": f"{species}.{event}.{axis}", "variant": variant,
                        "messages": [
                            {"role": "system", "content": config["system_prompt"]},
                            {"role": "user", "content": json.dumps(data, separators=(",", ":"))},
                        ],
                    }


if __name__ == "__main__":
    for row in probes():
        print(json.dumps(row, ensure_ascii=True))
