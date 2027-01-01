// Generates site/ for https://fastmask.pnut.pl. Run from the repo root: `bun site-src/build.ts`.
// Static HTML only, no scripts. Facts come from README.md, marketing/copy and the app source.
import { mkdirSync, readFileSync, writeFileSync, copyFileSync } from "node:fs";
import { dirname, join } from "node:path";

function showcase(lang: "en" | "pl", playUrl: string) {
  return readFileSync(join(import.meta.dir, "showcase-" + lang + ".html"), "utf8").replace("PLAY_URL", playUrl);
}

function relatedApp(lang: "en" | "pl") {
  return lang === "en" ? `<a class="pn-related" href="https://dotenote.pnut.pl/"><span>Also by pnut</span><strong>DoteNote</strong> Five notes you can swipe between.</a>` : `<a class="pn-related" href="https://dotenote.pnut.pl/pl/"><span>Także od pnut</span><strong>DoteNote</strong> Pięć notatek. Zmieniasz je jednym gestem.</a>`;
}

// Umami, self-hosted and cookieless: tracker on every page, store clicks as "play-click" events.
// Same rules as ~/.claude/skills/ship/Tools/UmamiTag.ts (production host only, Do Not Track honoured, no SRI).
const UMAMI = "https://analityka.tri.ovh";
const UMAMI_TAG = `<script defer src="${UMAMI}/script.js" data-website-id="dce8542c-5a4e-4d0c-a2ca-ca88deea0b4d" data-domains="fastmask.pnut.pl" data-do-not-track="true"></script>`;
const withUmami = (rel: string, s: string, jsonldAfterUmami?: unknown[]) => {
  if (!rel.endsWith(".html")) return s;
  const tagged = s.replace(/<a (?=[^>]*href="https:\/\/play\.google\.com\/)/g, '<a data-umami-event="play-click" ');
  const ldAfter = (jsonldAfterUmami ?? []).map((j) => `<script type="application/ld+json">${JSON.stringify(j)}</script>`).join("\n");
  return tagged.replace("</head>", ldAfter ? `${UMAMI_TAG}\n${ldAfter}\n</head>` : `${UMAMI_TAG}\n</head>`);
};


const ROOT = join(import.meta.dir, "..");
const SITE = join(ROOT, "site");
const ORIGIN = "https://fastmask.pnut.pl";
const PKG = "com.fastmask";
const GITHUB = "https://github.com/pawelorzech/FastMask";
const PRIVACY = "https://pawelorzech.github.io/FastMask/privacy.html";
const TOKENS = "https://app.fastmail.com/settings/security/tokens";

const play = (campaign: string) =>
  `https://play.google.com/store/apps/details?id=${PKG}&amp;referrer=utm_source%3Dfastmask.pnut.pl%26utm_medium%3Dweb%26utm_campaign%3D${campaign}`;
const playRaw = (campaign: string) => play(campaign).replaceAll("&amp;", "&");

type Lang = "en" | "pl";
type Faq = { q: string; a: string };

// ---------- shapes (same Material 3 Expressive cookie as the in-app mark) ----------
const cookie = [1, 0.9861, 0.9524, 0.9187, 0.9048, 0.9187, 0.9524, 0.9861];
// ---------- copy ----------
const T = {
  en: {
    htmlLang: "en",
    home: "/",
    other: "/pl/",
    otherName: "Polski",
    otherLang: "pl",
    nav: { label: "Main", features: "Features", guide: "Android guide", privacy: "Privacy", github: "GitHub" },
    skip: "Skip to content",
    getPlay: "Get it on Google Play",
    apk: "or download the APK from GitHub",
    footDisclaimer:
      "FastMask is an unofficial, independent client. It is not affiliated with or endorsed by Fastmail Pty Ltd. \"Fastmail\" is a trademark of Fastmail Pty Ltd, used only to describe the service this app works with. Google Play and the Google Play logo are trademarks of Google LLC.",
    footLinks: { privacy: "Privacy policy", terms: "Terms", src: "Source code (MIT)", contact: "Contact" },
    studio: "A pnut app by",
  },
  pl: {
    htmlLang: "pl",
    home: "/pl/",
    other: "/",
    otherName: "English",
    otherLang: "en",
    nav: { label: "Główna", features: "Funkcje", guide: "Poradnik", privacy: "Prywatność", github: "GitHub" },
    skip: "Przejdź do treści",
    getPlay: "Pobierz w Google Play",
    apk: "albo pobierz APK z GitHuba",
    footDisclaimer:
      "FastMask to nieoficjalna, niezależna aplikacja. Nie jest powiązana z Fastmail Pty Ltd ani przez nią polecana. „Fastmail” to znak towarowy Fastmail Pty Ltd, użyty wyłącznie do opisu usługi, z którą aplikacja współpracuje. Google Play i logo Google Play są znakami towarowymi Google LLC.",
    footLinks: { privacy: "Polityka prywatności", terms: "Regulamin", src: "Kod źródłowy (MIT)", contact: "Kontakt" },
    studio: "Aplikacja pnut, autor:",
  },
} as const;

const faqEn: Faq[] = [
  {
    q: "What is FastMask?",
    a: "FastMask is a free, open-source Android app for managing Fastmail masked email addresses. You can browse, search, create, edit, switch off, archive and restore masks from your phone, without opening Fastmail in a browser.",
  },
  {
    q: "Is FastMask made by Fastmail?",
    a: "No. FastMask is an independent, unofficial project by Paweł Orzech. It is not affiliated with or endorsed by Fastmail Pty Ltd. It uses Fastmail's public JMAP API with a token that you create yourself.",
  },
  {
    q: "What do I need to use FastMask?",
    a: "An Android 8.0 (API 26) or newer phone, a Fastmail account with Masked Email access (a paid Fastmail plan), and a Fastmail API token with the Masked Email permission. Demo mode shows the whole interface without any account or token.",
  },
  {
    q: "What does FastMask do with my API token?",
    a: "The token is stored encrypted on your device (Android Keystore-backed EncryptedSharedPreferences) and sent as a bearer token only to Fastmail's API over HTTPS. Server-provided JMAP URLs are restricted to Fastmail hosts before they receive the token. There is no FastMask server in between. Signing out removes the account data from the device.",
  },
  {
    q: "Is FastMask free?",
    a: "Yes. Creating, editing, switching off and archiving masks is free, with no ads. An optional one-time FastMask Pro purchase on Google Play adds five accent themes, an app lock (fingerprint, face or screen lock) and CSV export of your masks. There is no subscription. The price is shown in Google Play.",
  },
  {
    q: "Does FastMask track me?",
    a: "There is no analytics SDK, no advertising ID and no screen or event tracking. Optional crash reports go to Firebase Crashlytics and to a self-hosted error tracker run by the developer in the EU, are on by default and can be switched off in Settings; they never include your masks, descriptions, domains, email address or token. Purchases and updates go through Google Play.",
  },
  {
    q: "Does it work offline?",
    a: "You can read the last downloaded list of masks offline and open any cached mask in full-screen large text, NATO phonetic spelling or QR code mode. The list is kept as an encrypted snapshot on the device, tied to the account that wrote it, and deleted when you sign out.",
  },
  {
    q: "Why can't I take screenshots inside the app?",
    a: "Release builds mark the app as secure (Android's FLAG_SECURE). That blocks screenshots, screen recording and Recents previews so masked addresses and the token do not leak to other apps or the task switcher.",
  },
];

const faqPl: Faq[] = [
  {
    q: "Czym jest FastMask?",
    a: "FastMask to darmowa aplikacja na Androida z otwartym kodem do zarządzania maskami e-mail z Fastmaila. Z telefonu przeglądasz, wyszukujesz, tworzysz, edytujesz, wyłączasz, archiwizujesz i przywracasz maski, bez otwierania Fastmaila w przeglądarce.",
  },
  {
    q: "Czy FastMask robi Fastmail?",
    a: "Nie. FastMask to niezależny, nieoficjalny projekt Pawła Orzecha. Nie jest powiązany z Fastmail Pty Ltd ani przez nią polecany. Korzysta z publicznego API JMAP Fastmaila i tokenu, który tworzysz sam.",
  },
  {
    q: "Czego potrzebuję, żeby korzystać z FastMask?",
    a: "Telefonu z Androidem 8.0 (API 26) lub nowszym, konta Fastmail z dostępem do masek (płatny plan Fastmaila) i tokenu API Fastmaila z uprawnieniem Masked Email. Tryb demo pokazuje cały interfejs bez konta i tokenu.",
  },
  {
    q: "Co FastMask robi z moim tokenem API?",
    a: "Token jest zapisany na urządzeniu w postaci zaszyfrowanej (EncryptedSharedPreferences oparte na Android Keystore) i wysyłany jako token bearer wyłącznie do API Fastmaila przez HTTPS. Adresy JMAP podane przez serwer są ograniczone do hostów Fastmaila, zanim dostaną token. Pośredniego serwera FastMask nie ma. Wylogowanie usuwa z urządzenia dane konta.",
  },
  {
    q: "Czy FastMask jest darmowy?",
    a: "Tak. Tworzenie, edycja, wyłączanie i archiwizowanie masek jest darmowe i bez reklam. Opcjonalny, jednorazowy zakup FastMask Pro w Google Play dodaje pięć motywów kolorystycznych, blokadę aplikacji (odcisk palca, twarz albo blokada ekranu) i eksport masek do CSV. Bez subskrypcji. Cenę widać w Google Play.",
  },
  {
    q: "Czy FastMask mnie śledzi?",
    a: "Nie ma SDK analitycznego, identyfikatora reklamowego ani śledzenia ekranów i zdarzeń. Opcjonalne raporty o awariach trafiają do Firebase Crashlytics i do własnego systemu dewelopera w UE, są domyślnie włączone i wyłączysz je w Ustawieniach; nigdy nie zawierają masek, opisów, domen, adresu e-mail ani tokenu. Zakupy i aktualizacje idą przez Google Play.",
  },
  {
    q: "Czy działa bez internetu?",
    a: "Ostatnio pobraną listę masek możesz czytać offline i otwierać każdą zapisaną maskę na pełnym ekranie w trybie dużego tekstu, alfabetu fonetycznego NATO albo kodu QR. Lista jest przechowywana jako zaszyfrowana migawka na urządzeniu, przypisana do konta, które ją zapisało, i usuwana przy wylogowaniu.",
  },
  {
    q: "Dlaczego w aplikacji nie zrobię zrzutu ekranu?",
    a: "Wydania Release oznaczają aplikację jako zabezpieczoną (FLAG_SECURE w Androidzie). Blokuje to zrzuty ekranu, nagrywanie ekranu i podgląd w ostatnich aplikacjach, żeby adresy masek i token nie wyciekały do innych aplikacji ani przełącznika zadań.",
  },
];

const shots = (lang: Lang) =>
  lang === "en"
    ? [
        ["app-01", "FastMask list of masked emails with select and sort buttons, search, Pinned, Active, Off and Archived filters with counts, and a Pinned section at the top", "Every mask at a glance"],
        ["app-02", "A mask's detail screen with a big Copy email address button and an Active and Off switch", "Copy, switch on or off, edit"],
        ["app-03", "New mask form with a live preview of the address, and prefix, domain, note and URL fields", "Create a mask with a live preview"],
        ["app-04", "Selection mode with two masks selected and Enable, Disable and Archive actions at the bottom", "Select several, switch off at once"],
        ["app-05", "Settings with color themes, language, app lock and crash report switch", "Colors, language, app lock"],
        ["app-06", "The mask list in the dark theme", "Light and dark"],
        ["app-07", "New mask form with a banner warning that a mask for this domain already exists, showing it with Copy and Open buttons", "A warning before you duplicate a site"],
        ["app-08", "Full-screen offline presentation view showing NATO phonetic spelling for a masked address with Large, Phonetic and QR mode tabs", "Spell an address aloud offline"],
        ["app-09", "Full-screen offline QR code display for a masked email address with an Include mailto: toggle", "Scan a mask as a QR code"],
        ["app-10", "FastMask home screen widget showing a New mask button and optional pinned and recent masks with one-tap copy", "Home screen widget"],
      ]
    : [
        ["app-01", "Lista masek e-mail w FastMask z przyciskami zaznaczania i sortowania, wyszukiwarką, filtrami Przypięte, Aktywne, Wyłączone i Zarchiwizowane z licznikami oraz sekcją Przypięte na górze", "Wszystkie maski na jednym ekranie"],
        ["app-02", "Ekran szczegółów maski z dużym przyciskiem kopiowania adresu i przełącznikiem Aktywna/Wyłączona", "Kopiuj, włączaj i wyłączaj, edytuj"],
        ["app-03", "Formularz nowej maski z podglądem adresu na żywo oraz polami prefiksu, domeny, notatki i adresu URL", "Nowa maska z podglądem na żywo"],
        ["app-04", "Tryb zaznaczania z dwiema zaznaczonymi maskami i przyciskami Włącz, Wyłącz i Archiwizuj na dole", "Zaznacz kilka, wyłącz naraz"],
        ["app-05", "Ustawienia z motywami kolorystycznymi, językiem, blokadą aplikacji i przełącznikiem raportów o awariach", "Kolory, język, blokada aplikacji"],
        ["app-06", "Lista masek w ciemnym motywie", "Jasny i ciemny motyw"],
        ["app-07", "Formularz nowej maski z ostrzeżeniem, że maska dla tej domeny już istnieje, z przyciskami Kopiuj i Otwórz", "Ostrzeżenie, zanim zdublujesz stronę"],
        ["app-08", "Pełnoekranowy widok offline z literowaniem fonetycznym NATO dla maskowanego adresu i przełącznikiem Duży, Fonetyczny i QR", "Literuj adres fonetycznie offline"],
        ["app-09", "Pełnoekranowy kod QR offline dla maskowanego adresu e-mail z przełącznikiem Dołącz mailto:", "Pokaż maskę jako kod QR"],
        ["app-10", "Widżet FastMask na ekranie głównym z przyciskiem Nowa maska oraz opcjonalną listą przypiętych i ostatnich masek z kopiowaniem jednym dotknięciem", "Widżet ekranu głównego"],
      ];

// ---------- page shell ----------
type Meta = {
  lang: Lang;
  path: string;
  title: string;
  desc: string;
  alt?: string;
  hreflangSelf?: boolean;
  jsonld?: unknown[];
  jsonldAfterBlank?: boolean;
  jsonldAfterUmami?: boolean;
  langSwitch?: boolean;
  footLead?: string;
  compactMain?: boolean;
  trailingBlankLine?: boolean;
  body: string;
};

function shell(m: Meta): string {
  const t = T[m.lang];
  const url = ORIGIN + m.path;
  const alt = m.alt
    ? `<link rel="alternate" hreflang="${t.otherLang}" href="${ORIGIN}${m.alt}">\n<link rel="alternate" hreflang="${m.lang}" href="${url}">\n<link rel="alternate" hreflang="x-default" href="${ORIGIN}${m.lang === "en" ? m.path : m.alt}">\n`
    : m.hreflangSelf
      ? `<link rel="alternate" hreflang="${m.lang}" href="${url}">\n<link rel="alternate" hreflang="x-default" href="${url}">\n`
      : "";
  const ldScripts = (m.jsonld ?? []).map((j) => `<script type="application/ld+json">${JSON.stringify(j)}</script>`).join("\n");
  const ld = m.jsonldAfterUmami ? "\n" : ldScripts ? `${m.jsonldAfterBlank ? "\n" : ""}${ldScripts}\n` : "\n";
  const switchHref = m.alt ?? (m.langSwitch ? t.other : undefined);
  const switchLink = switchHref ? `<a href="${switchHref}" hreflang="${t.otherLang}" lang="${t.otherLang}">${t.otherName}</a>` : "";
  const footLead = m.footLead ? `${m.footLead} ` : "";
  const related = m.path === t.home ? `${relatedApp(m.lang)}\n` : m.compactMain ? "" : "\n";
  return `<!doctype html>
<html lang="${t.htmlLang}">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${m.title}</title>
<meta name="description" content="${m.desc}">
<link rel="canonical" href="${url}">
${alt}<meta name="theme-color" content="#FFF8F0" media="(prefers-color-scheme: light)">
<meta name="theme-color" content="#1C1008" media="(prefers-color-scheme: dark)">
<link rel="icon" type="image/png" sizes="48x48" href="/assets/favicon.png">
<link rel="apple-touch-icon" href="/assets/apple-touch-icon.png">
<meta property="og:type" content="website">
<meta property="og:site_name" content="FastMask">
<meta property="og:title" content="${m.title}">
<meta property="og:description" content="${m.desc}">
<meta property="og:url" content="${url}">
<meta property="og:image" content="${ORIGIN}/assets/og.png">
<meta name="twitter:card" content="summary_large_image">
<link rel="preload" href="/assets/fonts/google-sans-flex.ttf" as="font" type="font/ttf" crossorigin>
<link rel="stylesheet" href="/assets/site.css">
<link rel="stylesheet" href="/assets/showcase.css">
<link rel="stylesheet" href="/assets/product.css">
${ld}</head>
<body>
<a class="skip" href="#main">${t.skip}</a>
<header class="wrap top">
  <div class="pn-identity"><a class="brand" href="${t.home}"><img src="/assets/icon-96.webp" width="36" height="36" alt="">FastMask</a><a class="pn-by" href="https://pnut.pl/${m.lang === "pl" ? "pl/index.html" : ""}">${m.lang === "pl" ? "od" : "by"} <b>pnut</b></a></div>
  <nav aria-label="${t.nav.label}">
    <a href="${t.home}#features">${t.nav.features}</a>
    <a href="${m.lang === "en" ? "/fastmail-masked-email-android/" : "/pl/fastmail-maski-email-android/"}">${t.nav.guide}</a>
    <a class="opt" href="${PRIVACY}">${t.nav.privacy}</a>
    <a class="opt" href="${GITHUB}">${t.nav.github}</a>
    ${switchLink}
  </nav>
</header>
<main id="main">
${m.body}
${related}</main>
<footer class="foot">
  <div class="wrap">
    <p class="links">${footLead}<a href="${PRIVACY}">${t.footLinks.privacy}</a> <a href="https://pawelorzech.github.io/FastMask/terms.html">${t.footLinks.terms}</a> <a href="${GITHUB}">${t.footLinks.src}</a> <a href="mailto:pawel@orzech.me">${t.footLinks.contact}</a></p>
    <p class="fine">${t.footDisclaimer}</p>
    <p class="fine">${t.studio} <a href="https://pawel.orzech.me">Paweł Orzech</a></p>
    <p class="fine"><a href="https://pnut.pl/">${m.lang === "en" ? "More apps from pnut" : "Więcej aplikacji od pnut"}</a></p>
  </div>
</footer>
</body>
</html>
${m.trailingBlankLine ? "\n" : ""}`;
}

const faqHtml = (faq: Faq[]) =>
  faq.map((f) => `<details class="faq"><summary>${f.q}</summary><p>${f.a}</p></details>`).join("\n");

const strip = (s: string) => s.replace(/<[^>]+>/g, "").replaceAll("&amp;", "&");
const faqLd = (faq: Faq[]) => ({
  "@context": "https://schema.org",
  "@type": "FAQPage",
  mainEntity: faq.map((f) => ({ "@type": "Question", name: strip(f.q), acceptedAnswer: { "@type": "Answer", text: strip(f.a) } })),
});

const appLd = (lang: Lang, url: string, description: string) => ({
  "@context": "https://schema.org",
  "@type": "MobileApplication", "@id": "https://fastmask.pnut.pl/#app",
  name: "FastMask",
  url,
  inLanguage: lang,
  operatingSystem: "Android",
  applicationCategory: "UtilitiesApplication",
  description,
  downloadUrl: playRaw(lang === "en" ? "home" : "home-pl"),
  installUrl: playRaw(lang === "en" ? "home" : "home-pl"),
  license: "https://opensource.org/licenses/MIT",
  codeRepository: GITHUB,
  isAccessibleForFree: true,
  image: `${ORIGIN}/assets/og.png`,
  offers: {
    "@type": "Offer",
    price: "0",
    priceCurrency: "USD",
    description: lang === "en" ? "Free. Optional one-time FastMask Pro in-app purchase; price shown in Google Play." : "Za darmo. Opcjonalny jednorazowy zakup FastMask Pro w aplikacji; cena w Google Play.",
  },
  author: { "@type": "Person", "@id": "https://pnut.pl/#author", name: "Paweł Orzech", url: "https://pawel.orzech.me" },
});

const cta = (lang: Lang, campaign: string) => `<div class="cta">
  <a class="btn" href="${play(campaign)}">${T[lang].getPlay}</a>
  <a class="plain" href="${GITHUB}/releases/latest">${T[lang].apk}</a>
</div>`;

function figures(lang: Lang, count: number): string {
  return shots(lang)
    .slice(0, count)
    .map(
      ([f, alt, cap], i) =>
        `<figure class="shot"><img src="/assets/${f}.webp" width="540" height="1212" alt="${alt}"${i === 0 ? "" : ' loading="lazy"'} decoding="async"><figcaption>${cap}</figcaption></figure>`,
    )
    .join("\n");
}

// ---------- home ----------
function home(lang: Lang): string {
  const en = lang === "en";
  const faq = en ? faqEn : faqPl;
  const path = en ? "/" : "/pl/";
  const title = en ? "FastMask: Fastmail masked email app for Android" : "FastMask: aplikacja do masek e-mail Fastmail na Androida";
  const desc = en
    ? "FastMask is a free, open-source Android app to create and manage Fastmail masked email addresses. No ads, no analytics, MIT licensed. Unofficial, not affiliated with Fastmail."
    : "FastMask to darmowa aplikacja na Androida z otwartym kodem do tworzenia i zarządzania maskami e-mail z Fastmaila. Bez reklam i analityki, licencja MIT. Nieoficjalna, niepowiązana z Fastmail.";

  const body = en
    ? `${showcase(lang, play(lang === "en" ? "home" : "home-pl"))}

<section class="band" id="what">
  <div class="wrap split">
    <div>
      <h2>Get in, copy an address, get back to what you were doing.</h2>
      <p class="kicker">A masked email is a forwarding address that keeps your real inbox private. Use a different one for every website, see which one leaked or got sold, and turn that one off.</p>
    </div>
    <ul class="feat" id="features">
      <li><strong>Every mask at a glance</strong><span>Sorted by latest activity, or by last message, date created, site or address (FastMask remembers your choice). Pin frequent masks to the top and filter by Pinned, Active, Off and Archived with live counts.</span></li>
      <li><strong>Configurable swipe actions</strong><span>Swipe mask rows left or right to toggle active/off, pin/unpin or archive. Choose what each direction does in Settings.</span></li>
      <li><strong>Select several</strong><span>Turn many masks on or off, or archive them together, with undo.</span></li>
      <li><strong>One-tap copy &amp; offline display</strong><span>Copy an address straight from the list or detail screen (marked sensitive on Android 13+), or open a full-screen offline view with adjustable large text, NATO phonetic spelling and a QR code.</span></li>
      <li><strong>Create in seconds</strong><span>Random address, or choose a prefix, site or domain, note, URL and initial state. If you already have a mask for that site, a warning shows it, and the new address is copied for you.</span></li>
      <li><strong>Switch off, archive, undo</strong><span>Switch a mask between Active and Off, archive it so new mail bounces, and undo an archive.</span></li>
      <li><strong>Home screen widget &amp; quick access</strong><span>Create masks from the home screen widget, Quick Settings tile, long-press launcher shortcut, or by sharing a link to FastMask. The widget hides addresses by default until you turn the list on, in Settings or from the widget itself (pinned masks appear first, and app lock or sign-out hides them again).</span></li>
      <li><strong>Offline reading</strong><span>The last downloaded list stays readable without a connection as an encrypted snapshot, including full-screen phonetic and QR display.</span></li>
      <li><strong>Watch alerts</strong><span>Watch a mask and get a notification when new mail arrives on it; the app checks Fastmail in the background.</span></li>
      <li><strong>Encrypted backup</strong><span>Back up preferences, pinned and watched masks to a file encrypted with your passphrase, and restore them from it.</span></li>
      <li><strong>Try it first</strong><span>Demo mode shows everything with no account or token. Demo changes are never saved.</span></li>
      <li><strong>20 languages</strong><span>Including right-to-left layouts and an in-app language picker.</span></li>
    </ul>
  </div>
</section>

<section class="wrap shotsec" aria-labelledby="shots-h">
  <h2 id="shots-h">The app</h2>
  <div class="shots">
${figures(lang, 10)}
  </div>
</section>

<section class="band">
  <div class="wrap split">
    <div>
      <h2 id="price">Free. Pro is optional and one-time.</h2>
      <p class="kicker">Creating, editing, switching off and archiving masks costs nothing and has no ads. FastMask Pro is a single optional purchase on Google Play, not a subscription. The price is shown in Google Play.</p>
    </div>
    <ul class="feat">
      <li><strong>Five accent themes</strong><span>Amber, Ink, Sage, Plum and Cobalt, on top of wallpaper colors on Android 12 and newer.</span></li>
      <li><strong>App lock</strong><span>Fingerprint, face or screen lock, using Android's own system prompt.</span></li>
      <li><strong>CSV export</strong><span>Export all your masks through Android's share sheet, after a privacy confirmation. The file is generated on the device and cleaned up after an hour.</span></li>
    </ul>
  </div>
</section>

<section class="wrap" id="privacy">
  <h2>Built so there is little to protect, then protected anyway.</h2>
  <ul class="points">
    <li><strong>No ads, no analytics, no server of ours</strong><span>Your masks go between your phone and Fastmail over HTTPS. Cleartext traffic is off, and trust for the Fastmail API is limited to the system certificate store.</span></li>
    <li><strong>Your token stays on your phone</strong><span>It is encrypted with a key held in Android Keystore. App backup and device transfer are switched off for app data.</span></li>
    <li><strong>Screenshots blocked in release builds</strong><span>Screen capture, screen recording and Recents previews are blocked, so addresses do not leak into the task switcher.</span></li>
    <li><strong>Crash reports are optional</strong><span>Firebase Crashlytics and the developer's own error tracker in the EU, on by default, off in Settings. Reports never include your masks, email address or token.</span></li>
  </ul>
  <p><a href="${PRIVACY}">Read the full privacy policy</a></p>
</section>

<section class="band" id="start">
  <div class="wrap split">
    <div>
      <h2>Start in two minutes.</h2>
      <p class="kicker">You need a paid Fastmail plan, Android 8.0 or newer, and an API token with only the Masked Email permission.</p>
      <p><a href="/fastmail-masked-email-android/">Step-by-step guide: Fastmail masked email on Android</a></p>
    </div>
    <ol class="steps">
      <li>Create an API token in <a href="${TOKENS}">Fastmail settings, Privacy &amp; Security</a>. Select only <strong>Masked Email</strong>.</li>
      <li>Install FastMask from Google Play.</li>
      <li>Paste the token into FastMask once. The sign-in screen has the same walkthrough and a paste button.</li>
    </ol>
  </div>
</section>

<section class="wrap" id="open">
  <h2>Open source, MIT licensed.</h2>
  <p>Read the code, file an issue or send a pull request. FastMask is an independent project and is not affiliated with Fastmail.</p>
  <p><a class="plain" href="${GITHUB}">FastMask on GitHub</a> · <a class="plain" href="${GITHUB}/issues">Report an issue</a></p>
</section>

<section class="wrap faqs" id="faq">
  <h2>Questions</h2>
${faqHtml(faq)}
</section>`
    : `${showcase(lang, play(lang === "en" ? "home" : "home-pl"))}

<section class="band" id="what">
  <div class="wrap split">
    <div>
      <h2>Wejdź, skopiuj adres, wróć do tego, co robiłeś.</h2>
      <p class="kicker">Maska e-mail to adres przekierowujący, który chroni prawdziwą skrzynkę. Dla każdej strony inny adres, widzisz, który wyciekł albo został sprzedany, i wyłączasz właśnie ten.</p>
    </div>
    <ul class="feat" id="features">
      <li><strong>Wszystkie maski na jednym ekranie</strong><span>Domyślnie od ostatniej aktywności, ale możesz sortować też po ostatniej wiadomości, dacie utworzenia, stronie albo adresie (wybór zostaje zapamiętany). Przypinaj ważne maski na górze listy i filtruj po Przypiętych, Aktywnych, Wyłączonych i Zarchiwizowanych z licznikami.</span></li>
      <li><strong>Konfigurowalne gesty przesuwania</strong><span>Przesuwaj wiersze w lewo lub w prawo, żeby włączać/wyłączać, przypinać albo archiwizować maski. Oba kierunki ustawisz w Ustawieniach.</span></li>
      <li><strong>Zaznacz kilka</strong><span>Włączasz, wyłączasz albo archiwizujesz wiele masek naraz, z możliwością cofnięcia.</span></li>
      <li><strong>Kopiowanie i pełny ekran offline</strong><span>Adres kopiujesz jednym dotknięciem (na Androidzie 13+ oznaczany jako wrażliwy) albo otwierasz pełnoekranowy widok offline z dużym tekstem, alfabetem fonetycznym NATO i kodem QR.</span></li>
      <li><strong>Nowa maska w kilka sekund</strong><span>Losowy adres albo własny prefiks, strona lub domena, notatka, adres URL i stan początkowy. Jeśli maska dla tej strony już istnieje, ostrzeżenie ją pokaże, a nowy adres zostanie skopiowany za Ciebie.</span></li>
      <li><strong>Wyłącz, zarchiwizuj, cofnij</strong><span>Przełączasz maskę między Aktywną a Wyłączoną, archiwizujesz ją (nowe maile są odrzucane) i cofasz archiwizację.</span></li>
      <li><strong>Widżet ekranu głównego i szybki dostęp</strong><span>Twórz maski z widżetu ekranu głównego, kafelka szybkich ustawień, skrótu ikony albo udostępniając link do FastMask. Widżet ukrywa adresy domyślnie, dopóki nie włączysz listy w Ustawieniach albo z samego widżetu (przypięte maski są pierwsze, a blokada aplikacji lub wylogowanie znów je ukrywa).</span></li>
      <li><strong>Odczyt bez internetu</strong><span>Ostatnio pobrana lista zostaje czytelna bez połączenia jako zaszyfrowana migawka, łącznie z pełnoekranowym widokiem fonetycznym i kodem QR.</span></li>
      <li><strong>Alerty obserwowanych masek</strong><span>Obserwuj maskę, a dostaniesz powiadomienie o nowej wiadomości; aplikacja sprawdza Fastmail w tle.</span></li>
      <li><strong>Zaszyfrowana kopia zapasowa</strong><span>Zapisz ustawienia oraz przypięte i obserwowane maski do pliku zaszyfrowanego Twoim hasłem i przywróć je z niego.</span></li>
      <li><strong>Najpierw wypróbuj</strong><span>Tryb demo pokazuje wszystko bez konta i tokenu. Zmiany w demo nigdy się nie zapisują.</span></li>
      <li><strong>20 języków</strong><span>Z układami od prawej do lewej i wyborem języka w aplikacji.</span></li>
    </ul>
  </div>
</section>

<section class="wrap shotsec" aria-labelledby="shots-h">
  <h2 id="shots-h">Aplikacja</h2>
  <div class="shots">
${figures(lang, 10)}
  </div>
</section>

<section class="band">
  <div class="wrap split">
    <div>
      <h2 id="price">Za darmo. Pro jest opcjonalne i jednorazowe.</h2>
      <p class="kicker">Tworzenie, edycja, wyłączanie i archiwizowanie masek nic nie kosztuje i obywa się bez reklam. FastMask Pro to jeden opcjonalny zakup w Google Play, nie subskrypcja. Cenę widać w Google Play.</p>
    </div>
    <ul class="feat">
      <li><strong>Pięć motywów kolorystycznych</strong><span>Amber, Ink, Sage, Plum i Cobalt, obok kolorów tapety na Androidzie 12 i nowszym.</span></li>
      <li><strong>Blokada aplikacji</strong><span>Odcisk palca, twarz albo blokada ekranu, przez systemowe okno Androida.</span></li>
      <li><strong>Eksport do CSV</strong><span>Wszystkie maski przez systemowe menu udostępniania, po potwierdzeniu dotyczącym prywatności. Plik powstaje na urządzeniu i jest sprzątany po godzinie.</span></li>
    </ul>
  </div>
</section>

<section class="wrap" id="privacy">
  <h2>Tak zbudowana, żeby było mało do chronienia, a i tak chroniona.</h2>
  <ul class="points">
    <li><strong>Bez reklam, analityki i naszego serwera</strong><span>Maski wędrują między telefonem a Fastmailem przez HTTPS. Ruch nieszyfrowany jest wyłączony, a zaufanie dla API Fastmaila ogranicza się do systemowego magazynu certyfikatów.</span></li>
    <li><strong>Token zostaje na telefonie</strong><span>Jest szyfrowany kluczem z Android Keystore. Kopia zapasowa aplikacji i przenoszenie danych między urządzeniami są wyłączone.</span></li>
    <li><strong>Zrzuty ekranu zablokowane w wydaniach Release</strong><span>Zrzuty, nagrywanie ekranu i podgląd w ostatnich aplikacjach są zablokowane, więc adresy nie trafiają do przełącznika zadań.</span></li>
    <li><strong>Raporty o awariach są opcjonalne</strong><span>Firebase Crashlytics i własny system dewelopera w UE, domyślnie włączone, wyłączasz w Ustawieniach. Raporty nigdy nie zawierają masek, adresu e-mail ani tokenu.</span></li>
  </ul>
  <p><a href="${PRIVACY}">Cała polityka prywatności (po angielsku)</a></p>
</section>

<section class="band" id="start">
  <div class="wrap split">
    <div>
      <h2>Start w dwie minuty.</h2>
      <p class="kicker">Potrzebujesz płatnego planu Fastmail, Androida 8.0 lub nowszego i tokenu API wyłącznie z uprawnieniem Masked Email.</p>
      <p><a href="/pl/fastmail-maski-email-android/">Poradnik krok po kroku: maski e-mail Fastmail na Androidzie</a></p>
    </div>
    <ol class="steps">
      <li>Utwórz token API w <a href="${TOKENS}">ustawieniach Fastmaila, <span lang="en">Privacy &amp; Security</span></a>. Zaznacz tylko <strong>Masked Email</strong>.</li>
      <li>Zainstaluj FastMask z Google Play.</li>
      <li>Wklej token do FastMask raz. Ekran logowania ma ten sam opis i przycisk wklejania.</li>
    </ol>
  </div>
</section>

<section class="wrap" id="open">
  <h2>Otwarty kod, licencja MIT.</h2>
  <p>Czytaj kod, zgłaszaj błędy albo wyślij pull request. FastMask to niezależny projekt, niepowiązany z Fastmail.</p>
  <p><a class="plain" href="${GITHUB}">FastMask na GitHubie</a> · <a class="plain" href="${GITHUB}/issues">Zgłoś błąd</a></p>
</section>

<section class="wrap faqs" id="faq">
  <h2>Pytania</h2>
${faqHtml(faq)}
</section>`;

  return shell({
    lang,
    path,
    title,
    desc,
    alt: en ? "/pl/" : "/",
    jsonld: [appLd(lang, ORIGIN + path, desc), faqLd(faq)],
    footLead: en ? `<a href="/fastmail-masked-email-android/">Setup guide</a> <a href="/fastmail-alias-manager-android/">Alias manager</a>` : undefined,
    trailingBlankLine: en,
    body,
  });
}

const guideLd = {
  "@context": "https://schema.org",
  "@graph": [
    {
      "@type": ["SoftwareApplication", "MobileApplication"],
      "@id": "https://fastmask.pnut.pl/#app",
      name: "FastMask",
      url: "https://fastmask.pnut.pl/",
      inLanguage: "en",
      operatingSystem: "Android 8.0 or later",
      applicationCategory: "UtilitiesApplication",
      downloadUrl: "https://play.google.com/store/apps/details?id=com.fastmask",
      license: "https://opensource.org/licenses/MIT",
      codeRepository: "https://github.com/pawelorzech/FastMask",
      isAccessibleForFree: true,
      offers: { "@type": "Offer", price: "0", priceCurrency: "USD", description: "Free, no ads. Optional one-time FastMask Pro purchase on Google Play." },
      author: { "@type": "Person", "@id": "https://pnut.pl/#author", name: "Paweł Orzech", url: "https://pawel.orzech.me" },
    },
    {
      "@type": "FAQPage",
      mainEntity: [
        {
          "@type": "Question",
          name: "What permission does FastMask need on a Fastmail API token?",
          acceptedAnswer: { "@type": "Answer", text: "Only the Masked Email permission. Nothing else is needed, and FastMask rejects tokens without it." },
        },
        {
          "@type": "Question",
          name: "Where is my Fastmail API token stored?",
          acceptedAnswer: { "@type": "Answer", text: "It is stored encrypted on your Android device (Android Keystore-backed) and sent only to Fastmail's JMAP API over HTTPS. There is no FastMask server." },
        },
      ],
    },
  ],
};

const guideLdPl = {
  "@context": "https://schema.org",
  "@graph": [
    {
      "@type": "SoftwareApplication",
      "@id": "https://fastmask.pnut.pl/#app",
      name: "FastMask",
      operatingSystem: "Android",
      applicationCategory: "UtilitiesApplication",
      url: "https://fastmask.pnut.pl/pl/",
      downloadUrl: "https://play.google.com/store/apps/details?id=com.fastmask",
      installUrl: "https://play.google.com/store/apps/details?id=com.fastmask",
      description:
        "Niezależna aplikacja z otwartym kodem (MIT) na Androida do tworzenia i zarządzania maskami e-mail Fastmail przez oficjalny token API Fastmaila. Niepowiązana z Fastmail Pty Ltd.",
      inLanguage: ["en", "pl"],
      offers: {
        "@type": "Offer",
        price: "0",
        priceCurrency: "USD",
        availability: "https://schema.org/InStock",
        url: "https://play.google.com/store/apps/details?id=com.fastmask",
        description:
          "Podstawowe funkcje są darmowe i bez reklam. Opcjonalny, jednorazowy zakup FastMask Pro w Google Play odblokowuje dodatkowe motywy, blokadę aplikacji i eksport do CSV. Bez subskrypcji.",
      },
      author: { "@type": "Person", "@id": "https://pnut.pl/#author", name: "Paweł Orzech", url: "https://pawel.orzech.me" },
    },
    {
      "@type": "FAQPage",
      mainEntity: [
        {
          "@type": "Question",
          name: "Jak połączyć FastMask z kontem Fastmail na Androidzie?",
          acceptedAnswer: {
            "@type": "Answer",
            text: "Utwórz w ustawieniach Fastmaila nowy token API z uprawnieniem Masked Email i wklej go w FastMask. Token jest zapisywany zaszyfrowany w Android Keystore i wysyłany wyłącznie bezpośrednio do API Fastmaila przez HTTPS.",
          },
        },
        {
          "@type": "Question",
          name: "Czy FastMask wysyła moje maski e-mail na zewnętrzny serwer?",
          acceptedAnswer: {
            "@type": "Answer",
            text: "Nie. FastMask nie ma własnego serwera, analityki ani identyfikatora reklamowego. Aplikacja komunikuje się wyłącznie z API Fastmaila, a pobrana lista masek jest zapisywana na urządzeniu jako zaszyfrowana migawka do odczytu offline.",
          },
        },
        {
          "@type": "Question",
          name: "Czy FastMask jest darmowy i otwartoźródłowy?",
          acceptedAnswer: {
            "@type": "Answer",
            text: "Tak. Podstawowe funkcje FastMask są darmowe i bez reklam, a kod źródłowy jest dostępny na licencji MIT na GitHubie. Opcjonalny, jednorazowy zakup FastMask Pro w Google Play dodaje pięć motywów kolorystycznych, blokadę aplikacji i eksport do CSV.",
          },
        },
      ],
    },
  ],
};

const aliasFaq: Faq[] = [
  {
    q: "Can I use Fastmail Masked Email on Android without 1Password?",
    a: "Yes. FastMask connects directly to Fastmail's JMAP API using a Masked Email API token you generate in Fastmail Settings. You do not need 1Password, Bitwarden or any third-party relay server.",
  },
  {
    q: "How fast can I create a masked email address on Android?",
    a: "You can create a new masked email from the home screen widget, a Quick Settings tile, a long-press launcher shortcut, or by sharing a link from your browser to FastMask. The new address is copied automatically, and you can name a Quick Mask right from its notification.",
  },
  {
    q: "Can FastMask notify me when mail arrives on a masked address?",
    a: "Yes. You can watch any mask in FastMask and receive a notification when new mail arrives on it, checked directly against Fastmail in the background.",
  },
  {
    q: "Can I read my masked email addresses offline or spell one out over the phone?",
    a: "Yes. FastMask keeps an encrypted offline snapshot of your last downloaded list and includes a full-screen offline view with adjustable large text, NATO phonetic spelling and a QR code (with optional mailto:).",
  },
  {
    q: "What is free and what requires FastMask Pro?",
    a: "All core alias management features are free with no ads: creating, searching, pinning, swipe actions, bulk actions, widget, Quick Settings tile, watch alerts, offline display and encrypted backup. FastMask Pro is an optional one-time purchase on Google Play that adds five accent themes, an app lock and CSV export.",
  },
];

const aliasLd = {
  "@context": "https://schema.org",
  "@graph": [
    {
      "@type": ["SoftwareApplication", "MobileApplication"],
      "@id": "https://fastmask.pnut.pl/#app",
      name: "FastMask",
      url: "https://fastmask.pnut.pl/",
      inLanguage: "en",
      operatingSystem: "Android 8.0 or later",
      applicationCategory: "UtilitiesApplication",
      description:
        "Free, open-source (MIT) Android alias manager for Fastmail Masked Email. Create, search, pin, swipe, watch, switch off and archive masked addresses directly via Fastmail's JMAP API with no 1Password subscription required.",
      downloadUrl: playRaw("alias-manager"),
      installUrl: playRaw("alias-manager"),
      license: "https://opensource.org/licenses/MIT",
      codeRepository: "https://github.com/pawelorzech/FastMask",
      isAccessibleForFree: true,
      image: "https://fastmask.pnut.pl/assets/og.png",
      offers: {
        "@type": "Offer",
        price: "0",
        priceCurrency: "USD",
        description: "Free, no ads. Optional one-time FastMask Pro purchase on Google Play (five accent themes, app lock, CSV export). No subscription.",
      },
      author: { "@type": "Person", "@id": "https://pnut.pl/#author", name: "Paweł Orzech", url: "https://pawel.orzech.me" },
    },
    { "@type": "FAQPage", mainEntity: aliasFaq.map((f) => ({ "@type": "Question", name: strip(f.q), acceptedAnswer: { "@type": "Answer", text: strip(f.a) } })) },
  ],
};

// ---------- intent page ----------
function intent(lang: Lang): string {
  const en = lang === "en";
  const path = en ? "/fastmail-masked-email-android/" : "/pl/fastmail-maski-email-android/";
  const title = en ? "How to create and manage Fastmail masked email on Android" : "Jak tworzyć maski e-mail Fastmail na Androidzie i nimi zarządzać";
  const desc = en
    ? "Step-by-step: create a Fastmail API token with the Masked Email permission, then create, copy, switch off and archive masked email addresses on Android with the free open-source FastMask app."
    : "Krok po kroku: utwórz token API Fastmaila z uprawnieniem Masked Email, a potem twórz, kopiuj, wyłączaj i archiwizuj maski e-mail na Androidzie w darmowej aplikacji FastMask z otwartym kodem.";

  const body = en
    ? `<article class="wrap doc">
  <h1>How to create and manage Fastmail masked email on Android</h1>
  <p class="answer"><strong>Short answer:</strong> create a Fastmail API token that has only the Masked Email permission, install an Android client such as FastMask (free, open source, unofficial), paste the token once, and you can create, copy, switch off and archive masks from your phone. Fastmail's own web interface also offers masked email; this guide covers doing it from a native Android app.</p>
  ${cta(lang, "guide")}

  <h2>What you need</h2>
  <ul>
    <li>A Fastmail account with Masked Email access (a paid Fastmail plan).</li>
    <li>An Android 8.0 (API 26) or newer phone.</li>
    <li>A Fastmail API token with the <strong>Masked Email</strong> permission.</li>
  </ul>

  <h2>Step 1. Create the API token</h2>
  <ol>
    <li>Sign in to Fastmail on the web and open <a href="${TOKENS}">Settings, Privacy &amp; Security</a>.</li>
    <li>In <strong>Connected apps &amp; API tokens</strong>, choose <strong>Manage API tokens</strong>.</li>
    <li>Create a new token and select <strong>only Masked Email</strong>. Nothing else is needed.</li>
    <li>Copy the token before closing the dialog. Fastmail will not show it again.</li>
  </ol>
  <p>FastMask's sign-in screen shows the same walkthrough, links to the token page and has a paste button. A token without the Masked Email permission is rejected with a specific error.</p>

  <h2>Step 2. Install and sign in</h2>
  <p>Install <a href="${play("guide")}">FastMask from Google Play</a> (or the APK from <a href="${GITHUB}/releases/latest">GitHub Releases</a>, which can lag behind Play) and paste the token. Want to look around first? Demo mode shows the full interface without any account or token, and never saves changes.</p>

  <h2>Step 3. Create and manage masks</h2>
  <ul>
    <li><strong>Create:</strong> tap Random mask for a fresh address, or New mask to choose a prefix, site or domain, note, URL and initial state. A preview of the address updates as you type. If a mask for that site already exists, a warning shows it with Copy and Open buttons, and the new address is copied for you.</li>
    <li><strong>Copy or display offline:</strong> copy in one tap from the list or detail screen, or open a full-screen offline view with adjustable large text, NATO phonetic spelling and a QR code (with optional <code>mailto:</code>).</li>
    <li><strong>Pin, find and sort:</strong> pin frequently used masks to the top and filter by Pinned, Active, Off or Archived with live counts. Search shows matches in each filter and offers to create a mask for what you typed. Sort by last activity, last message, date created, site or address; FastMask remembers your choice.</li>
    <li><strong>Swipe actions:</strong> swipe mask rows left or right to toggle active/off, pin/unpin or archive; configure both directions in Settings.</li>
    <li><strong>Select several:</strong> turn masks on or off or archive them together, with undo.</li>
    <li><strong>Switch off:</strong> set a mask to Off when a site starts sending spam. The address stays yours; mail to it stops being delivered.</li>
    <li><strong>Archive and undo:</strong> archive a mask so new mail bounces, and restore it with Undo.</li>
    <li><strong>Home screen widget &amp; quick access:</strong> create masks from the home screen widget, Quick Settings tile, long-press launcher shortcut, or by sharing a link to FastMask. You can name a Quick Mask right from its notification. The widget hides addresses by default until you turn the list on, in Settings or from the widget itself (pinned masks appear first, and app lock or sign-out hides them again).</li>
    <li><strong>Watch alerts:</strong> watch a mask and get a notification when new mail arrives on it; the app checks Fastmail in the background.</li>
    <li><strong>Encrypted backup:</strong> back up preferences, pinned and watched masks to a file encrypted with your passphrase, and restore them from it.</li>
  </ul>

  <h2>What needs the token, and what FastMask does with it</h2>
  <ul>
    <li><strong>Needs the token:</strong> everything that touches your real masks: listing, creating, editing, switching off, archiving. Demo mode needs nothing.</li>
    <li><strong>Where it goes:</strong> the token is stored encrypted on the device (Android Keystore-backed) and sent as a bearer token only to Fastmail's API over HTTPS. JMAP URLs supplied by the server are restricted to Fastmail hosts before they receive it.</li>
    <li><strong>What is not sent:</strong> there is no FastMask server, no analytics and no advertising ID. Optional crash reports (on by default, off in Settings) go to Firebase Crashlytics and to the developer's own error tracker in the EU, and never include masks, descriptions, domains, your email address or the token. Purchases and updates go through Google Play.</li>
    <li><strong>On the device:</strong> a downloaded list is kept as an encrypted snapshot for offline reading and deleted when you sign out. Release builds block screenshots, screen recording and Recents previews.</li>
  </ul>
  <p>To revoke access at any time, delete the token in Fastmail's API token settings.</p>

  <h2>Free and Pro</h2>
  <p>Core features are free with no ads. An optional one-time FastMask Pro purchase on Google Play adds five accent themes, an app lock and CSV export. No subscription; the price is shown in Google Play.</p>

  <h2>Not affiliated with Fastmail</h2>
  <p>FastMask is an independent, open-source (MIT) project by <a href="https://pawel.orzech.me">Paweł Orzech</a>. It is not affiliated with or endorsed by Fastmail Pty Ltd. Source: <a href="${GITHUB}">${GITHUB.replace("https://", "")}</a>.</p>

  <p><a href="/fastmail-alias-manager-android/">Fastmail alias manager for Android (widget, alerts, offline mode)</a> · <a href="/">Back to FastMask</a></p>
</article>`
    : `<article class="wrap doc">
  <h1>Jak tworzyć maski e-mail Fastmail na Androidzie i nimi zarządzać</h1>
  <p class="answer"><strong>Krótko:</strong> utwórz token API Fastmaila wyłącznie z uprawnieniem Masked Email, zainstaluj klienta na Androida, np. FastMask (darmowy, z otwartym kodem, nieoficjalny), wklej token raz i z telefonu tworzysz, kopiujesz, wyłączasz i archiwizujesz maski. Maski e-mail są też w webowym interfejsie Fastmaila; ten poradnik opisuje robienie tego z natywnej aplikacji na Androida.</p>
  ${cta(lang, "guide-pl")}

  <h2>Czego potrzebujesz</h2>
  <ul>
    <li>Konta Fastmail z dostępem do masek (płatny plan Fastmaila).</li>
    <li>Telefonu z Androidem 8.0 (API 26) lub nowszym.</li>
    <li>Tokenu API Fastmaila z uprawnieniem <strong>Masked Email</strong>.</li>
  </ul>

  <h2>Krok 1. Utwórz token API</h2>
  <ol>
    <li>Zaloguj się do Fastmaila w przeglądarce i otwórz <a href="${TOKENS}" lang="en">Settings, Privacy &amp; Security</a>.</li>
    <li>W sekcji <strong lang="en">Connected apps &amp; API tokens</strong> wybierz <strong lang="en">Manage API tokens</strong>.</li>
    <li>Utwórz nowy token i zaznacz <strong>tylko Masked Email</strong>. Nic więcej nie jest potrzebne.</li>
    <li>Skopiuj token, zanim zamkniesz okno. Fastmail nie pokaże go drugi raz.</li>
  </ol>
  <p>Ekran logowania w FastMask ma ten sam opis, link do strony z tokenami i przycisk wklejania. Token bez uprawnienia Masked Email jest odrzucany z konkretnym komunikatem.</p>

  <h2>Krok 2. Zainstaluj i zaloguj się</h2>
  <p>Zainstaluj <a href="${play("guide-pl")}">FastMask z Google Play</a> (albo APK z <a href="${GITHUB}/releases/latest">GitHub Releases</a>, które bywa starsze niż wersja w Play) i wklej token. Chcesz się najpierw rozejrzeć? Tryb demo pokazuje cały interfejs bez konta i tokenu i niczego nie zapisuje.</p>

  <h2>Krok 3. Twórz maski i nimi zarządzaj</h2>
  <ul>
    <li><strong>Tworzenie:</strong> Losowa maska daje świeży adres, Nowa maska pozwala wybrać prefiks, stronę lub domenę, notatkę, adres URL i stan początkowy. Podgląd adresu aktualizuje się na bieżąco. Jeśli maska dla tej strony już istnieje, ostrzeżenie pokaże ją z przyciskami Kopiuj i Otwórz, a nowy adres zostanie skopiowany za Ciebie.</li>
    <li><strong>Kopiowanie i wyświetlanie offline:</strong> kopiuj jednym dotknięciem na liście albo w szczegółach, lub otwórz pełnoekranowy widok offline z regulowanym dużym tekstem, alfabetem fonetycznym NATO i kodem QR (z opcjonalnym <code>mailto:</code>).</li>
    <li><strong>Przypinanie, szukanie i sortowanie:</strong> przypinaj często używane maski na górze listy i filtruj po Przypiętych, Aktywnych, Wyłączonych lub Zarchiwizowanych z licznikami. Wyszukiwarka pokazuje trafienia w każdym filtrze i proponuje utworzenie maski dla wpisanej frazy. Sortuj według ostatniej aktywności, ostatniej wiadomości, daty utworzenia, strony albo adresu; FastMask zapamiętuje wybór.</li>
    <li><strong>Gesty przesuwania:</strong> przesuwaj wiersze w lewo lub w prawo, żeby włączać/wyłączać, przypinać albo archiwizować maski; oba kierunki ustawisz w Ustawieniach.</li>
    <li><strong>Zaznaczanie kilku:</strong> włączaj, wyłączaj albo archiwizuj kilka masek naraz, z możliwością cofnięcia.</li>
    <li><strong>Wyłączanie:</strong> ustaw maskę na Wyłączoną, gdy strona zaczyna słać spam. Adres dalej jest Twój, poczta na niego przestaje być dostarczana.</li>
    <li><strong>Archiwizacja i cofanie:</strong> zarchiwizuj maskę, żeby nowe maile były odrzucane, i przywróć ją przyciskiem Cofnij.</li>
    <li><strong>Widżet ekranu głównego i szybki dostęp:</strong> twórz maski z widżetu ekranu głównego, kafelka szybkich ustawień, skrótu ikony albo udostępniając link do FastMask. Szybką maskę nazwiesz od razu w jej powiadomieniu. Widżet ukrywa adresy domyślnie, dopóki nie włączysz listy w Ustawieniach albo z samego widżetu (przypięte maski są pierwsze, a blokada aplikacji lub wylogowanie znów je ukrywa).</li>
    <li><strong>Alerty obserwowanych masek:</strong> obserwuj maskę, a dostaniesz powiadomienie o nowej wiadomości; aplikacja sprawdza Fastmail w tle.</li>
    <li><strong>Zaszyfrowana kopia zapasowa:</strong> zapisz ustawienia oraz przypięte i obserwowane maski do pliku zaszyfrowanego Twoim hasłem i przywróć je z niego.</li>
  </ul>

  <h2>Co wymaga tokenu i co z nim robi FastMask</h2>
  <ul>
    <li><strong>Wymaga tokenu:</strong> wszystko, co dotyka prawdziwych masek: lista, tworzenie, edycja, wyłączanie, archiwizacja. Tryb demo nie wymaga niczego.</li>
    <li><strong>Dokąd trafia:</strong> token jest zapisany na urządzeniu w postaci zaszyfrowanej (Android Keystore) i wysyłany jako token bearer wyłącznie do API Fastmaila przez HTTPS. Adresy JMAP podane przez serwer są ograniczone do hostów Fastmaila, zanim dostaną token.</li>
    <li><strong>Czego nie wysyła:</strong> nie ma serwera FastMask, analityki ani identyfikatora reklamowego. Opcjonalne raporty o awariach (domyślnie włączone, wyłączasz w Ustawieniach) trafiają do Firebase Crashlytics i do własnego systemu dewelopera w UE, i nigdy nie zawierają masek, opisów, domen, Twojego adresu e-mail ani tokenu. Zakupy i aktualizacje idą przez Google Play.</li>
    <li><strong>Na urządzeniu:</strong> pobrana lista jest trzymana jako zaszyfrowana migawka do czytania offline i usuwana przy wylogowaniu. Wydania Release blokują zrzuty ekranu, nagrywanie ekranu i podgląd w ostatnich aplikacjach.</li>
  </ul>
  <p>Dostęp cofniesz w każdej chwili, usuwając token w ustawieniach tokenów API Fastmaila.</p>

  <h2>Za darmo i Pro</h2>
  <p>Podstawowe funkcje są darmowe i bez reklam. Opcjonalny, jednorazowy zakup FastMask Pro w Google Play dodaje pięć motywów kolorystycznych, blokadę aplikacji i eksport do CSV. Bez subskrypcji; cenę widać w Google Play.</p>

  <h2>Niepowiązana z Fastmail</h2>
  <p>FastMask to niezależny projekt z otwartym kodem (MIT) autorstwa <a href="https://pawel.orzech.me">Pawła Orzecha</a>. Nie jest powiązany z Fastmail Pty Ltd ani przez nią polecany. Kod: <a href="${GITHUB}">${GITHUB.replace("https://", "")}</a>.</p>

  <p><a href="/pl/">Wróć do FastMask</a></p>
</article>`;

  return shell({
    lang,
    path,
    title,
    desc,
    alt: en ? "/pl/fastmail-maski-email-android/" : "/fastmail-masked-email-android/",
    jsonld: en ? [guideLd] : [guideLdPl],
    jsonldAfterBlank: en,
    jsonldAfterUmami: !en,
    trailingBlankLine: en,
    body,
  });
}

function aliasManager(): string {
  const body = `<article class="wrap doc">
  <h1>Fastmail alias manager for Android, without 1Password or the web app</h1>
  <p class="answer"><strong>Short answer:</strong> FastMask is a free, open-source (MIT) Android client built specifically for Fastmail Masked Email. It talks directly to Fastmail's JMAP API with a Masked Email-only token, so you can create, search, pause, archive and watch aliases from your phone without a 1Password subscription or opening Fastmail in a browser.</p>
  <div class="cta">
    <a class="btn" href="${play("alias-manager")}">Get it on Google Play</a>
    <a class="plain" href="${GITHUB}/releases/latest">or download the APK from GitHub</a>
  </div>

  <h2>Why use a dedicated Fastmail alias manager on Android</h2>
  <p>Fastmail's Masked Email feature works well on the web and inside 1Password, but on Android you often need a fresh address while signing up in another app, checking out in a store, or reading an address aloud at a counter. Opening a browser, signing in and digging into Settings breaks the flow.</p>
  <p>FastMask keeps your masked addresses one tap away while staying scoped strictly to the Masked Email permission.</p>

  <h2>Create an alias from anywhere on your phone</h2>
  <ul>
    <li><strong>Home screen widget:</strong> create a mask or copy a pinned address right from your home screen. Addresses stay hidden by default until you turn the list on, and hide again when the app is locked or signed out.</li>
    <li><strong>Quick Settings tile &amp; launcher shortcut:</strong> pull down the shade or long-press the app icon to generate a Quick Mask and name it straight from its notification.</li>
    <li><strong>Share a link:</strong> share a page from your browser to FastMask to prefill the site and URL; if a mask for that site already exists, FastMask warns you and offers Copy and Open buttons.</li>
    <li><strong>Custom or random:</strong> generate a random address in one tap, or pick a prefix, domain, note, URL and initial state with a live preview.</li>
  </ul>

  <h2>Manage, filter and watch existing masks</h2>
  <ul>
    <li><strong>Pin, filter and sort:</strong> pin frequent masks to the top, filter by Pinned, Active, Off or Archived with live counts, and sort by latest activity, last message, date created, site or address.</li>
    <li><strong>Swipe &amp; bulk actions:</strong> configure left and right swipe gestures to toggle active/off, pin/unpin or archive, or select several masks to enable, disable or archive together with undo.</li>
    <li><strong>Watch alerts:</strong> watch a mask and get a notification when new mail arrives on it, checked directly against Fastmail in the background.</li>
    <li><strong>Offline full-screen display:</strong> read your encrypted offline snapshot with adjustable large text, NATO phonetic spelling and a QR code (with optional <code>mailto:</code>) when giving an address in person or over the phone.</li>
    <li><strong>Encrypted backup:</strong> back up preferences, pinned and watched masks to a passphrase-encrypted file and restore them on another phone.</li>
  </ul>

  <h2>Privacy and honest limits</h2>
  <ul>
    <li><strong>Direct JMAP connection:</strong> your API token is stored encrypted on the device (Android Keystore-backed) and sent only to Fastmail hosts over HTTPS. There is no FastMask server, no analytics SDK and no ads.</li>
    <li><strong>Screen protection:</strong> release builds set Android's <code>FLAG_SECURE</code> to block screenshots, screen recording and Recents previews.</li>
    <li><strong>Requires a paid Fastmail plan:</strong> Masked Email is a Fastmail feature; FastMask is an unofficial, independent client and does not provide email hosting.</li>
    <li><strong>Android 8.0+ only:</strong> no iOS version. FastMask manages masked addresses only — it is not a full email inbox client.</li>
    <li><strong>Free vs. Pro:</strong> all core features above are free. An optional one-time FastMask Pro purchase on Google Play adds five accent themes, an app lock and CSV export. No subscription.</li>
  </ul>

  <h2>Questions</h2>
  <h3>Can I use Fastmail Masked Email on Android without 1Password?</h3>
  <p>Yes. FastMask connects directly to Fastmail's JMAP API using a Masked Email API token you generate in Fastmail Settings. You do not need 1Password, Bitwarden or any third-party relay server.</p>
  <h3>How fast can I create a masked email address on Android?</h3>
  <p>You can create a new masked email from the home screen widget, a Quick Settings tile, a long-press launcher shortcut, or by sharing a link from your browser to FastMask. The new address is copied automatically, and you can name a Quick Mask right from its notification.</p>
  <h3>Can FastMask notify me when mail arrives on a masked address?</h3>
  <p>Yes. You can watch any mask in FastMask and receive a notification when new mail arrives on it, checked directly against Fastmail in the background.</p>
  <h3>Can I read my masked email addresses offline or spell one out over the phone?</h3>
  <p>Yes. FastMask keeps an encrypted offline snapshot of your last downloaded list and includes a full-screen offline view with adjustable large text, NATO phonetic spelling and a QR code (with optional <code>mailto:</code>).</p>
  <h3>What is free and what requires FastMask Pro?</h3>
  <p>All core alias management features are free with no ads: creating, searching, pinning, swipe actions, bulk actions, widget, Quick Settings tile, watch alerts, offline display and encrypted backup. FastMask Pro is an optional one-time purchase on Google Play that adds five accent themes, an app lock and CSV export.</p>

  <p><a href="/fastmail-masked-email-android/">Step-by-step setup guide</a> · <a href="/">Back to FastMask</a></p>
</article>`;

  return shell({
    lang: "en",
    path: "/fastmail-alias-manager-android/",
    title: "Fastmail alias manager for Android (no 1Password needed) | FastMask",
    desc: "Manage Fastmail Masked Email aliases natively on Android without 1Password or opening the web app. Home screen widget, Quick Settings tile, watch alerts, offline NATO/QR display. Free, open source (MIT).",
    jsonld: [aliasLd],
    hreflangSelf: true,
    langSwitch: true,
    compactMain: true,
    trailingBlankLine: true,
    body,
  });
}

// ---------- static files ----------
function write(rel: string, content: string, jsonldAfterUmami?: unknown[]) {
  const f = join(SITE, rel);
  mkdirSync(dirname(f), { recursive: true });
  writeFileSync(f, withUmami(f, content, jsonldAfterUmami));
}

write("index.html", home("en"));
write("pl/index.html", home("pl"));
write("fastmail-masked-email-android/index.html", intent("en"));
write("pl/fastmail-maski-email-android/index.html", intent("pl"), [guideLdPl]);
write("fastmail-alias-manager-android/index.html", aliasManager());

write(
  "404.html",
  `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Page not found | FastMask</title>
<meta name="robots" content="noindex">
<link rel="icon" type="image/png" sizes="48x48" href="/assets/favicon.png">
<link rel="stylesheet" href="/assets/site.css">
</head>
<body>
<main class="wrap doc">
  <h1>Page not found</h1>
  <p>This page does not exist. <a href="/">Go to the FastMask home page</a> or read the <a href="/fastmail-masked-email-android/">guide to Fastmail masked email on Android</a>.</p>
  <p><a href="https://pnut.pl/">More apps from pnut</a></p>
</main>
</body>
</html>
`,
);

const bots = ["*", "GPTBot", "OAI-SearchBot", "ChatGPT-User", "ClaudeBot", "Claude-SearchBot", "Claude-User", "PerplexityBot", "Perplexity-User", "Google-Extended", "Applebot-Extended"];
write("ef85ca1822bd38c7b82c2a3892a3e389.txt", "ef85ca1822bd38c7b82c2a3892a3e389\n");
write("robots.txt", bots.map((b) => `User-agent: ${b}\nAllow: /\n`).join("\n") + `\nSitemap: ${ORIGIN}/sitemap.txt\n\n`);

write(
  "sitemap.txt",
  ["/", "/pl/", "/fastmail-masked-email-android/", "/pl/fastmail-maski-email-android/", "/fastmail-alias-manager-android/"].map((p) => ORIGIN + p).join("\n") + "\n\n",
);

write(
  "llms.txt",
  `# FastMask

> FastMask is a free, open-source (MIT) Android app for creating and managing Fastmail masked email addresses. It is an unofficial, independent client and is not affiliated with Fastmail Pty Ltd. Requires Android 8.0+ and a Fastmail API token with the Masked Email permission.

## What it is
- Native Android client for Fastmail Masked Email, talking to Fastmail's JMAP API directly (no FastMask server).
- Browse and search masks sorted by latest activity (or last message, date created, site, address); pin frequent masks to the top and filter by Pinned, Active, Off, Archived with counts; swipe rows left or right (toggle active/off, pin/unpin, or archive, configurable in Settings); select several for bulk enable, disable or archive; create (random or with prefix, domain, note, URL); edit; switch off; archive with undo.
- Create from a home screen widget (hides addresses by default until the list is switched on, in Settings or from the widget itself, prioritizes pinned masks, hides addresses when locked or signed out), a Quick Settings tile, a launcher shortcut or by sharing a link to the app. Demo mode needs no account. 20 languages.
- Encrypted offline snapshot of the last downloaded list, plus offline full-screen display with adjustable large text, NATO phonetic spelling, and QR code (optional mailto:).
- Watch a mask and get a notification when new mail arrives on it; the app checks Fastmail in the background.
- Back up preferences, pinned and watched masks to a file encrypted with your passphrase, and restore them from it.

## Who it is for
Fastmail users on Android (a paid Fastmail plan is needed for masked email) who want to manage masks without opening the Fastmail website.

## Pricing
Free, no ads. Optional one-time FastMask Pro purchase on Google Play (five accent themes, app lock, CSV export). No subscription. Price is shown in Google Play.

## Privacy
- Fastmail API token stored encrypted on the device; sent only to Fastmail's API over HTTPS.
- No analytics SDK, no advertising ID, no ads. Optional crash reports to Firebase Crashlytics and the developer's own error tracker in the EU (on by default, switchable off in Settings) never include masks, descriptions, domains, email address or token.
- Release builds block screenshots and screen recording (FLAG_SECURE). Purchases and updates go through Google Play.
- Privacy policy: ${PRIVACY}

## Links
- Home (EN): ${ORIGIN}/
- Home (PL): ${ORIGIN}/pl/
- Guide, how to create and manage Fastmail masked email on Android: ${ORIGIN}/fastmail-masked-email-android/
- Fastmail alias manager for Android (widget, watch alerts, offline NATO/QR display, no 1Password): ${ORIGIN}/fastmail-alias-manager-android/
- Google Play: ${playRaw("llms")}
- Source code and releases: ${GITHUB}
- [More apps from the same developer](https://pnut.pl/)
- Author: https://pawel.orzech.me

`,
);

write(
  "_headers",
  `/*
  Content-Security-Policy: default-src 'self'; script-src 'self' https://analityka.tri.ovh; style-src 'self'; img-src 'self'; font-src 'self'; connect-src https://analityka.tri.ovh; object-src 'none'; base-uri 'self'; form-action 'none'; frame-ancestors 'none'; upgrade-insecure-requests
  Referrer-Policy: strict-origin-when-cross-origin
  X-Content-Type-Options: nosniff
  Permissions-Policy: geolocation=(), camera=(), microphone=(), interest-cohort=()
  Strict-Transport-Security: max-age=31536000

/assets/*
  Cache-Control: public, max-age=86400, stale-while-revalidate=604800

/assets/fonts/*
  ! Cache-Control
  Cache-Control: public, max-age=31536000, immutable

/assets/*.css
  ! Cache-Control
  Cache-Control: no-cache

/
  ! Content-Type
  Content-Type: text/html; charset=utf-8

/fastmail-alias-manager-android/
  ! Content-Type
  Content-Type: text/html; charset=utf-8

/fastmail-masked-email-android/
  ! Content-Type
  Content-Type: text/html; charset=utf-8

/pl/
  ! Content-Type
  Content-Type: text/html; charset=utf-8

/pl/fastmail-maski-email-android/
  ! Content-Type
  Content-Type: text/html; charset=utf-8

/ef85ca1822bd38c7b82c2a3892a3e389.txt
  ! Content-Type
  Content-Type: text/plain; charset=utf-8

/llms.txt
  ! Content-Type
  Content-Type: text/plain; charset=utf-8

/robots.txt
  ! Content-Type
  Content-Type: text/plain; charset=utf-8

/sitemap.txt
  ! Content-Type
  Content-Type: text/plain; charset=utf-8
`,
);

// ---------- assets (copied from the repo, no network) ----------
const copy = (from: string, to: string) => {
  mkdirSync(dirname(join(SITE, to)), { recursive: true });
  copyFileSync(join(ROOT, from), join(SITE, to));
};
for (let i = 1; i <= 10; i++) {
  const n = String(i).padStart(2, "0");
  copy(`docs/assets/app-${n}.webp`, `assets/app-${n}.webp`);
}
copy("docs/assets/favicon.png", "assets/favicon.png");
copy("docs/assets/apple-touch-icon.png", "assets/apple-touch-icon.png");
copy("docs/assets/og.png", "assets/og.png");
copy("app/src/main/res/font/google_sans_flex.ttf", "assets/fonts/google-sans-flex.ttf");
copy("licenses/GoogleSansFlex-OFL.txt", "assets/fonts/OFL.txt");
copy("site-src/site.css", "assets/site.css");
copy("site-src/icon-96.webp", "assets/icon-96.webp");
console.log("site/ written");
