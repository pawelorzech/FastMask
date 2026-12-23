/**
 * Frames raw 1080x2400 demo-mode captures into 1080x1920 Play phone screenshots with a caption.
 *
 *   bun tools/play/FramePlay.ts <rawEnDir> <rawPlDir> <outDir>
 *
 * Each raw dir holds list.png, select.png, sort.png, dup.png, qr.png and widget.png (captures of the debug build in
 * demo mode, `--profile phone`, pl-PL for the Polish set; dup.png needs `FixtureReceiver --ez cache true` and amazon.com typed in the create
 * form). Missing raw files are skipped so individual shots can be re-framed without overwriting untouched ones (e.g. 05.png, 06.png).
 * A plain status bar (9:41, Wi-Fi, battery) is drawn over each capture, like the older shots 5-6.
 * Output: <outDir>/{en-US,pl-PL}/phoneScreenshots/NN.png.
 */
import { existsSync, mkdirSync } from "node:fs";
import { join, resolve } from "node:path";
import { spawnSync } from "node:child_process";

const [rawEn, rawPl, outArg] = process.argv.slice(2);
if (!rawEn || !rawPl || !outArg) throw new Error("usage: FramePlay.ts <rawEnDir> <rawPlDir> <outDir>");
const font = resolve(import.meta.dir, "../../app/src/main/res/font/google_sans_flex.ttf");
const shots: { raw: string; out: string; south?: boolean; en: string; pl: string }[] = [
  { raw: "list", out: "01", en: "Every mask,\\nat a glance", pl: "Wszystkie maski\\njak na dłoni" },
  { raw: "select", out: "02", en: "Select several,\\nswitch off at once", pl: "Zaznacz kilka,\\nwyłącz naraz" },
  { raw: "sort", out: "03", south: true, en: "Sort the way\\nyou think", pl: "Sortuj tak,\\njak myślisz" },
  { raw: "dup", out: "04", en: "A heads-up before\\nyou duplicate", pl: "Ostrzeżenie, zanim\\nzdublujesz maskę" },
  { raw: "qr", out: "07", en: "Spell or scan\\nany mask offline", pl: "Literuj lub pokaż\\nkod QR offline" },
  { raw: "widget", out: "08", en: "Create or copy\\nfrom home screen", pl: "Twórz i kopiuj\\nz ekranu głównego" },
];
const W = 1080, H = 1920, PW = 900, PH = 1560, STRIP = 58, INK_BAR = "#1B1B1F", TOP = 380, BG = "#DCE3FB", INK = "#1E2A55";

const magickBin = spawnSync("which", ["magick"]).status === 0 ? "magick" : "convert";

function run(args: string[]) {
  const r = spawnSync(magickBin, args, { encoding: "utf8" });
  if (r.status !== 0) throw new Error(`${magickBin} failed: ${r.stderr}`);
}

for (const [lang, dir, key] of [["en-US", rawEn, "en"], ["pl-PL", rawPl, "pl"]] as const) {
  const out = join(resolve(outArg), lang, "phoneScreenshots");
  mkdirSync(out, { recursive: true });
  shots.forEach((s, i) => {
    const src = join(resolve(dir), `${s.raw}.png`);
    if (!existsSync(src)) return;
    const phone = join(out, `.phone${i}.png`);
    // Scale to 900 wide, keep 1560 px (the sort sheet sits at the bottom, so keep the top inset strip plus the bottom part).
    const base = join(out, `.base${i}.png`);
    if (s.south) {
      run([src, "-resize", `${PW}x`, "(", "+clone", "-gravity", "North", "-crop", `${PW}x${STRIP}+0+0`, "+repage", ")", "(", "-clone", "0", "-gravity", "South", "-crop", `${PW}x${PH - STRIP}+0+0`, "+repage", ")", "-delete", "0", "-append", base]);
    } else {
      run([src, "-resize", `${PW}x`, "-gravity", "North", "-crop", `${PW}x${PH}+0+0`, "+repage", base]);
    }
    run([
      base, "-font", font, "-fill", INK_BAR, "-stroke", "none", "-pointsize", "30", "-gravity", "NorthWest", "-annotate", "+40+16", "9:41",
      "-draw", "path 'M 826,46 L 807,27 A 27,27 0 0,1 845,27 Z'",
      "-draw", "roundrectangle 856,22 869,46 3,3", "-draw", "rectangle 860,19 865,22",
      "(", "-size", `${PW}x${PH}`, "xc:black", "-fill", "white", "-draw", `roundrectangle 0,0 ${PW - 1},${PH + 80} 72,72`, ")",
      "-alpha", "off", "-compose", "CopyOpacity", "-composite",
      phone,
    ]);
    run([
      "-size", `${W}x${H}`, `xc:${BG}`,
      "-font", font, "-fill", INK, "-pointsize", "92", "-gravity", "North", "-interline-spacing", "-8", "-stroke", INK, "-strokewidth", "2.5",
      "-annotate", "+0+120", s[key].replace(/\\n/g, "\n"),
      "(", "-size", `${PW + 16}x${PH + 16}`, "xc:none", "-fill", INK, "-draw", `roundrectangle 0,0 ${PW + 15},${PH + 96} 80,80`, ")", "-gravity", "North", "-geometry", `+0+${TOP - 8}`, "-composite",
      phone, "-gravity", "North", "-geometry", `+0+${TOP}`, "-composite",
      join(out, `${s.out}.png`),
    ]);
  });
  spawnSync("sh", ["-c", `rm -f "${out}"/.phone*.png "${out}"/.base*.png`]);
}
console.log("framed", outArg);
