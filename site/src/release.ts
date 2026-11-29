// The one place the page learns what the current release is called. Change
// VERSION when a new one is published and every link follows.

export const VERSION = "0.1.0";
export const REPO = "https://github.com/AlenVelocity/fling";

const file = (name: string) => `${REPO}/releases/download/v${VERSION}/${name}`;

/** Installs the Mac app from Terminal. curl does not mark what it downloads, so Gatekeeper does not stop it. See public/install.sh. */
export const MAC_INSTALL = "curl -fsSL https://fling.alen.is/install.sh | sh";

type Download = {
  system: string;
  needs: string;
  name: string;
  href: string;
  note: string;
  /** A Terminal command that installs it, shown above the download. */
  command?: string;
};

export const DOWNLOADS: readonly Download[] = [
  {
    system: "Windows",
    needs: "Windows 10 or 11",
    name: `Fling_${VERSION}_x64-setup.exe`,
    href: file(`Fling_${VERSION}_x64-setup.exe`),
    note: "Not code-signed, so SmartScreen warns. Choose More info, then Run anyway.",
  },
  {
    system: "Mac",
    needs: "macOS 11 or later, Apple silicon or Intel",
    name: `Fling_${VERSION}_universal.dmg`,
    href: file(`Fling_${VERSION}_universal.dmg`),
    note: "Paste this into Terminal to install it without the macOS warning. The disk image is not notarised, so macOS refuses it once: open System Settings, Privacy & Security, and choose Open Anyway.",
    command: MAC_INSTALL,
  },
  {
    system: "Android",
    needs: "Android 13 or later",
    name: `Fling_${VERSION}.apk`,
    href: file(`Fling_${VERSION}.apk`),
    note: "Open the file on the phone and allow your browser to install apps when Android asks.",
  },
];
