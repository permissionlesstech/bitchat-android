#!/usr/bin/env python3
"""Builds the Google Play graphics from raw captures. See README.md in this folder.

usage: compose.py RAW_DIR OUT_DIR [--only TEXT]
"""
import argparse, os, pathlib, shutil, subprocess, sys, tempfile
from concurrent.futures import ThreadPoolExecutor

PAPER, INK = "#F4F2EE", "#141414"
SUNKEN, GREEN, ORANGE, PURPLE = "#E6E1D7", "#2F7A45", "#B54E08", "#83407E"

# name: (headline, background, text colour)
SLIDES = {
    "chat": ("Chat without<br>internet", PAPER, INK),
    "radar": ("Find<br>your crew", GREEN, PAPER),
    "walkie": ("Hold to talk.<br>They hear you live.", INK, PAPER),
    "globe": ("Drop in<br>anywhere on Earth", ORANGE, PAPER),
    "dm": ("Private chats,<br>encrypted", SUNKEN, INK),
    "group": ("Groups that work<br>off the grid", PAPER, INK),
    "messages": ("No phone number.<br>No account.", SUNKEN, INK),
    "feed": ("See what’s on<br>around you", PURPLE, PAPER),
    "themes": ("Paper by day.<br>Matrix by night.", SUNKEN, INK),
}

PHONE = ["chat", "radar", "walkie", "globe", "dm", "group", "feed", "themes"]
TABLET = ["chat", "radar", "globe", "walkie", "messages", "feed"]

CSS = """
@font-face{font-family:F;src:url('%(font)s');font-weight:100 1000;font-stretch:25%% 151%%}
*{margin:0;box-sizing:border-box}
body{width:%(w)dpx;height:%(h)dpx;overflow:hidden;background:%(bg)s;color:%(fg)s;font-family:F;position:relative}
h1{position:absolute;font-weight:680;font-stretch:104%%;letter-spacing:-.035em;line-height:1.02}
.d{position:absolute;background:#0B0B0B;box-shadow:0 0 0 2px #3a3835,0 40px 90px rgba(20,20,20,.30),0 8px 24px rgba(20,20,20,.18)}
.s{position:absolute;overflow:hidden;background-size:100%% 100%%}
.hole{position:absolute;background:#000;border-radius:50%%}
"""


def device(raw, left, top, width, aspect, bezel, radius, hole=False, bands=None, crease=False):
    height = width * aspect
    layers = ""
    for i, name in enumerate(bands or []):
        # A slanted part of the same screen in another theme.
        a, b = [(50, 134)][i]
        layers += (f"<div class=s style=\"inset:0;background-image:url('{raw}/{name}.png');"
                   f"clip-path:polygon({a + 9}% 0,{b + 9}% 0,{b - 9}% 100%,{a - 9}% 100%)\"></div>")
    if hole:
        r = width * .046
        layers += f"<div class=hole style='width:{r}px;height:{r}px;left:{(width - r) / 2}px;top:{width * .037}px'></div>"
    if crease:
        layers += ("<div style='position:absolute;top:0;bottom:0;left:48.5%;width:3%;background:linear-gradient("
                   "90deg,transparent,rgba(20,20,20,.055) 45%,rgba(255,255,255,.10) 55%,transparent)'></div>")
    return lambda name: (
        f"<div class=d style='left:{left - bezel}px;top:{top - bezel}px;width:{width + 2 * bezel}px;"
        f"height:{height + 2 * bezel}px;border-radius:{radius + bezel}px'>"
        f"<div class=s style=\"left:{bezel}px;top:{bezel}px;width:{width}px;height:{height}px;"
        f"border-radius:{radius}px;background-image:url('{raw}/{name}.png')\">{layers}</div></div>")


def title(text, size, left=None, top=0, width=None, center=False):
    place = f"left:0;right:0;text-align:center;top:{top}px" if center else f"left:{left}px;top:{top}px"
    return f"<h1 style='{place};font-size:{size}px'>{text}</h1>"


def phone(raw, slide, w, h):
    text = SLIDES[slide][0]
    width = 940 * w / 1440
    top = 540 * w / 1440 if h / w > 1.7 else 500 * w / 1440
    source, bands = ("p_chat", ["m_chat"]) if slide == "themes" else (f"p_{slide}", None)
    body = device(raw, (w - width) / 2, top, width, 2856 / 1280, width * .017, width * .1, True, bands)(source)
    return title(text, 142 * w / 1440, top=132 * w / 1440, center=True) + body


def tablet7(raw, slide, w, h):
    width = 1150
    return (title(SLIDES[slide][0], 142, top=140, center=True)
            + device(raw, (w - width) / 2, 560, width, 1.6, 34, 34)(f"s_{slide}"))


def wide(raw, slide, w, h, laptop=False):
    text = SLIDES[slide][0].replace("<br>", " ")
    width = 1690 if not laptop else 1640
    left, top = (w - width) / 2, 296 if not laptop else 270
    body = device(raw, left, top, width, .625, 30, 26 if not laptop else 14)(
        # In landscape the photo of the public chat ends up behind the header.
        "t_group" if slide == "chat" else f"t_{slide}")
    if laptop:
        base = top + width * .625 + 28
        body += (f"<div style='position:absolute;left:{left - 190}px;width:{width + 380}px;top:{base}px;height:46px;"
                 "background:linear-gradient(#D5D1C9,#A39E95);border-radius:6px 6px 40px 40px;"
                 "box-shadow:0 30px 60px rgba(20,20,20,.28)'></div>"
                 f"<div style='position:absolute;left:{w / 2 - 150}px;width:300px;top:{base}px;height:16px;"
                 "background:#8f8a81;border-radius:0 0 14px 14px'></div>")
    return title(text, 124, top=88, center=True) + body


def fold(raw, slide, w, h):
    text, aspect = SLIDES[slide][0], 2152 / 2076
    if h > w * 1.2:
        return phone(raw, slide, w, h)
    if w == h:
        width = 1560
        return (title(text.replace("<br>", " "), 128, top=126, center=True)
                + device(raw, (w - width) / 2, 390, width, aspect, 26, 56, crease=True)(f"f_{slide}"))
    width = 1390
    return (title(text.replace("<br>", " "), 132, top=118, center=True)
            + device(raw, (w - width) / 2, 360, width, aspect, 26, 56, crease=True)(f"f_{slide}"))


def feature(raw, slide, w, h):
    def tilted(name, left, top, width, turn):
        return f"<div style='position:absolute;inset:0;transform:rotate({turn}deg)'>" + device(
            raw, left, top, width, 2856 / 1280, 4, 23, True)(name) + "</div>"
    return (f"<h1 style='left:64px;top:128px;font-size:84px'>bitchat</h1>"
            f"<h1 style='left:67px;top:236px;font-size:42px;font-weight:480;letter-spacing:-.02em;line-height:1.15'>"
            f"Chat without<br>internet</h1>"
            + tilted("m_chat", 770, 92, 226, 7) + tilted("p_radar", 560, 48, 226, 7))


def jobs():
    for i, s in enumerate(PHONE, 1):
        yield "phoneScreenshots", f"{i}_{s}", phone, s, 1440, 2560
    for i, s in enumerate(TABLET, 1):
        yield "sevenInchScreenshots", f"{i}_{s}", tablet7, s, 1440, 2560
        yield "tenInchScreenshots", f"{i}_{s}", wide, s, 2560, 1440
        yield "chromebookScreenshots", f"{i}_{s}", lambda *a: wide(*a, laptop=True), s, 2560, 1440
    for i, (s, w, h) in enumerate([
        ("chat", 2160, 2160), ("globe", 2560, 1920), ("radar", 1600, 2560),
        ("walkie", 2160, 2160), ("messages", 2560, 1920), ("feed", 1600, 2560),
    ], 1):
        ratio = "1x1" if w == h else "4x3" if w > h else "10x16"
        yield "foldableScreenshots", f"{i}_{s}_{ratio}", fold, s, w, h
    yield "", "featureGraphic", feature, "chat", 1024, 500


WEAR = ["walkie", "radar", "chat", "dm", "info", "group"]


def main():
    args = argparse.ArgumentParser()
    args.add_argument("raw"), args.add_argument("out"), args.add_argument("--only", default="")
    args = args.parse_args()
    raw, out = pathlib.Path(args.raw).resolve(), pathlib.Path(args.out).resolve()
    chrome = os.environ.get("CHROME", "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome")
    font = os.environ["ROBOTO_FLEX"]
    tmp = pathlib.Path(tempfile.mkdtemp())

    def render(job):
        folder, name, build, slide, w, h = job
        _, bg, fg = SLIDES[slide]
        html = tmp / f"{folder}_{name}.html"
        html.write_text(f"<!doctype html><meta charset=utf-8><style>{CSS % dict(font=font, w=w, h=h, bg=bg, fg=fg)}"
                        f"</style>{build(raw, slide, w, h)}")
        target = out / folder / f"{name}.png"
        target.parent.mkdir(parents=True, exist_ok=True)
        shot = tmp / f"{folder}_{name}.png"
        subprocess.run([chrome, "--headless=new", f"--user-data-dir={tmp}/profile_{folder}_{name}", "--no-first-run",
                        "--hide-scrollbars", "--allow-file-access-from-files", "--force-device-scale-factor=1",
                        f"--window-size={w},{h}", f"--screenshot={shot}", html.as_uri()],
                       check=True, capture_output=True, timeout=60)
        flatten(shot, target)
        return target

    def flatten(source, target):
        """Play wants no transparency, and nobody needs the metadata."""
        subprocess.run(["magick", source, "-alpha", "off", "-strip", f"PNG24:{target}"], check=True)

    try:
        with ThreadPoolExecutor(4) as pool:
            for done in pool.map(render, [j for j in jobs() if args.only in f"{j[0]}/{j[1]}"]):
                print(done.relative_to(out))
        for i, name in enumerate(WEAR, 1):
            if args.only in f"wearScreenshots/{name}":
                (out / "wearScreenshots").mkdir(parents=True, exist_ok=True)
                flatten(raw / f"w_{name}.png", out / "wearScreenshots" / f"{i}_{name}.png")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
