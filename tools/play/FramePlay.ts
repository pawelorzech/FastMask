/**
 * Frames raw 1080x2400 demo-mode captures into 1080x1920 Play phone screenshots with a caption.
 *
 *   bun tools/play/FramePlay.ts <rawEnDir> <rawPlDir> <outDir>
 *
 * Each raw dir holds list.png, select.png and sort.png (apksim screenshots of the debug build in
 * demo mode, `--profile phone`, pl-PL for the Polish set). Output: <outDir>/{en-US,pl-PL}/phoneScreenshots/NN.png.
 */
import { mkdirSync } from "node:fs";
import { join, resolve } from "node:path";
import { spawnSync } from "node:child_process";

const [rawEn, rawPl, outArg] = process.argv.slice(2);
if (!rawEn || !rawPl || !outArg) throw new Error("usage: FramePlay.ts <rawEnDir> <rawPlDir> <outDir>");
const font = resolve(import.meta.dir, "../../app/src/main/res/font/google_sans_flex.ttf");
const shots: { raw: string; south?: boolean; en: string; pl: string }[] = [
  { raw: "list", en: "Every mask,\\nat a glance", pl: "Wszystkie maski\\njak na dłoni" },
  { raw: "select", en: "Select several,\\nswitch off at once", pl: "Zaznacz kilka,\\nwyłącz naraz" },
  { raw: "sort", south: true, en: "Sort the way\\nyou think", pl: "Sortuj tak,\\njak myślisz" },
];
const W = 1080, H = 1920, PW = 900, PH = 1560, TOP = 380, BG = "#DCE3FB", INK = "#1E2A55";

function run(args: string[]) {
  const r = spawnSync("magick", args, { encoding: "utf8" });
  if (r.status !== 0) throw new Error(`magick failed: ${r.stderr}`);
}

for (const [lang, dir, key] of [["en-US", rawEn, "en"], ["pl-PL", rawPl, "pl"]] as const) {
  const out = join(resolve(outArg), lang, "phoneScreenshots");
  mkdirSync(out, { recursive: true });
  shots.forEach((s, i) => {
    const phone = join(out, `.phone${i}.png`);
    // Scale to 900 wide, keep the top 1560 px, round the corners, add an ink outline.
    run([
      join(resolve(dir), `${s.raw}.png`), "-resize", `${PW}x`, "-gravity", s.south ? "South" : "North", "-crop", `${PW}x${PH}+0+0`, "+repage",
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
      join(out, `${String(i + 1).padStart(2, "0")}.png`),
    ]);
  });
  spawnSync("sh", ["-c", `rm -f "${out}"/.phone*.png`]);
}
console.log("framed", outArg);
