"""Versioned, local model assets for the optional Music-CTC + Sylla engine."""
import hashlib
import json
import pathlib
import subprocess
import sys
from contextvars import ContextVar

listener = ContextVar("listener", default=None)

MUSIC = "mrfakename/w2v-bert-2.0-music-lyrics-ctc/resolve/1be91455793f86de803ac0707303a0998e423ce1"
SYLLA = "radiant-lyrics/sylla-600m-v1/resolve/0a228acf0c1351ad0e2734604ee921d497d861e8"
VOCAB = "2d9fa2ffb8a0b24ddc33cd30b6a7217dcda08a0a55115d50df9cd9ee23aae6ff"
WEIGHT_BYTES = 2325850852
ASSETS = {
    "music": (MUSIC, {
        "config.json": "e6783eb91bda47dac26e32c7ed0abf8cbaf8d558b28fa3e85788030b76b11e55",
        "preprocessor_config.json": "8e6281aad64f97e40534135a59dcc5d33571efae376f2a25adf5551951897ab4",
        "vocab.json": VOCAB,
        "README.md": "9b593421e4692d984fed9458db32a114a05aefe9c5f6a0454cc8fe985d4e3a1e",
        "model.safetensors": "4293e75411c7fca47d553a0237fefe37694bf004253e9e4fe6fd7c84483d5b9d",
    }),
    "sylla": (SYLLA, {
        "config.json": "b1c416b5f172db84aee2cfca5c8224d35993989c74d82a68d3c80815f8dc661f",
        "preprocessor_config.json": "9c6008e1229e6914e5c11df2f673c3a0af5fd6ad442426a4b4eb3a4c11d78264",
        "vocab.json": VOCAB,
        "README.md": "fa36b9cd8ed73a9f4612630e7191f91ca9a30bb81a451cf2c4750c7ae2e9ecde",
        "LICENSE": "3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986",
        "NOTICE": "d0bd8c5c8b8b6679903e4ec359aed25a18d5cbbdf1408e17a7567a895749b8e6",
        "bg_head.safetensors": "c6d939babc45e1770a9bdd7d12a811eecf7fcd82006163c50cd343d0856f7e9f",
        "model.safetensors": "bc8d8e504eabec5538027623b376e3f560691c2fb134c1a8fc6081bd10e86716",
    }),
}


def progress(value, detail):
    callback = listener.get()
    if callback:
        callback(value, detail)
    elif not __package__:
        print(json.dumps({"progress": value, "detail": detail}), flush=True)


def valid(path, digest):
    if not path.is_file():
        return False
    checksum = hashlib.sha256()
    with path.open("rb") as handle:
        for block in iter(lambda: handle.read(1024 * 1024), b""):
            checksum.update(block)
    return checksum.hexdigest() == digest


def fetch(url, destination, digest, notify):
    if valid(destination, digest):
        return
    temporary = destination.with_suffix(destination.suffix + ".partial")
    # A failed transfer never replaces an installed file. Resume large transfers.
    command = ["/usr/bin/curl", "-q", "-fsSL", "--proto", "=https", "--connect-timeout", "25",
               "--speed-limit", "1024", "--speed-time", "60", "--retry", "2", "-o", str(temporary)]
    if temporary.is_file():
        if valid(temporary, digest):
            temporary.replace(destination)
            return
        if destination.name == "model.safetensors" and temporary.stat().st_size < WEIGHT_BYTES:
            command.extend(["-C", "-"])
        else:
            temporary.unlink()
    with subprocess.Popen([*command, url]) as transfer:
        while True:
            try:
                status = transfer.wait(timeout=1)
                break
            except subprocess.TimeoutExpired:
                if temporary.exists() and destination.name == "model.safetensors":
                    notify(temporary.stat().st_size / WEIGHT_BYTES)
    if status:
        if status in (22, 33, 36):
            temporary.unlink(missing_ok=True)
        raise RuntimeError(f"No pude descargar {destination.name}. Revisa la conexión y reintenta.")
    if not valid(temporary, digest):
        temporary.unlink(missing_ok=True)
        raise RuntimeError(f"Falló la verificación SHA-256 de {destination.name}.")
    temporary.replace(destination)


def install(root):
    for i, (folder, (repo, files)) in enumerate(ASSETS.items()):
        name = ("Music-CTC", "Sylla")[i]
        start = 0.10 + i * 0.19
        progress(start, f"Verificando {name}…")
        directory = root / folder
        directory.mkdir(parents=True, exist_ok=True)
        for filename, digest in files.items():
            fetch(f"https://huggingface.co/{repo}/{filename}", directory / filename, digest,
                  lambda fraction: progress(start + fraction * 0.19, f"Descargando {name} · {fraction:.0%}"))


if __name__ == "__main__":
    install(pathlib.Path(sys.argv[1]))
