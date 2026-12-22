/**
 * One-off fix (1.13.2): in 18 locales the archive flow was translated as "delete"
 * ("Delete email?", "This action cannot be undone"), although archiving is
 * reversible and the list even offers Undo. Rewrites the four archive strings
 * per locale, using each locale's own word from `list_archived_snackbar`.
 *
 *   bun tools/i18n/fix-archive-wording.ts
 */
import { readFileSync, writeFileSync } from "node:fs";

const RES = new URL("../../app/src/main/res/", import.meta.url).pathname;
type Row = [filter: string, state: string, button: string, confirm: string];

const T: Record<string, Row> = {
  de: ["Archiviert", "Archiviert", "Maske archivieren", "Archivieren"],
  es: ["Archivados", "Archivado", "Archivar máscara", "Archivar"],
  fr: ["Archivés", "Archivé", "Archiver le masque", "Archiver"],
  it: ["Archiviate", "Archiviata", "Archivia maschera", "Archivia"],
  pt: ["Arquivados", "Arquivado", "Arquivar máscara", "Arquivar"],
  nl: ["Gearchiveerd", "Gearchiveerd", "Masker archiveren", "Archiveren"],
  ru: ["Архивные", "Архивирована", "Архивировать маску", "Архивировать"],
  uk: ["Архівні", "Архівована", "Архівувати маску", "Архівувати"],
  tr: ["Arşivlenmiş", "Arşivlenmiş", "Maskeyi arşivle", "Arşivle"],
  ar: ["مؤرشف", "مؤرشف", "أرشفة القناع", "أرشفة"],
  hi: ["संग्रहीत", "संग्रहीत", "मास्क संग्रहीत करें", "संग्रहीत करें"],
  bn: ["আর্কাইভ করা", "আর্কাইভ করা", "মাস্ক আর্কাইভ করুন", "আর্কাইভ করুন"],
  id: ["Diarsipkan", "Diarsipkan", "Arsipkan topeng", "Arsipkan"],
  ja: ["アーカイブ済み", "アーカイブ済み", "マスクをアーカイブ", "アーカイブ"],
  ko: ["보관됨", "보관됨", "마스크 보관", "보관"],
  th: ["เก็บถาวรแล้ว", "เก็บถาวรแล้ว", "เก็บถาวรหน้ากาก", "เก็บถาวร"],
  vi: ["Đã lưu trữ", "Đã lưu trữ", "Lưu trữ mặt nạ", "Lưu trữ"],
  "b+zh+Hans": ["已存档", "已存档", "存档面具", "存档"],
};
const KEYS = [
  "filter_deleted",
  "state_deleted",
  "email_detail_delete",
  "email_detail_delete_confirm",
] as const;

const xml = (s: string) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/'/g, "\\'").replace(/"/g, '\\"');

for (const [locale, row] of Object.entries(T)) {
  const file = `${RES}values-${locale}/strings.xml`;
  let text = readFileSync(file, "utf8");
  KEYS.forEach((key, i) => {
    const re = new RegExp(`(<string name="${key}"[^>]*>)([\\s\\S]*?)(</string>)`);
    if (!re.test(text)) throw new Error(`${locale}: ${key} not found`);
    text = text.replace(re, (_m, open, _old, close) => open + xml(row[i]) + close);
  });
  writeFileSync(file, text);
  console.log(`values-${locale}: ${KEYS.length} strings`);
}
