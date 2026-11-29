// The one place the page learns what the current release is called. Change
// VERSION when a new one is published and every link follows.

export const VERSION = "0.1.0";
export const REPO = "https://github.com/AlenVelocity/fling";

const file = (name: string) => `${REPO}/releases/download/v${VERSION}/${name}`;

export const DOWNLOADS = [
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
    note: "Not notarised, so macOS refuses once. Open System Settings, Privacy & Security, and choose Open Anyway.",
  },
  {
    system: "Android",
    needs: "Android 13 or later",
    name: `Fling_${VERSION}.apk`,
    href: file(`Fling_${VERSION}.apk`),
    note: "Open the file on the phone and allow your browser to install apps when Android asks.",
  },
] as const;
