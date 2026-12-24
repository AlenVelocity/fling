export const VERSION = "0.2.0";
export const REPO = "https://github.com/AlenVelocity/fling";
export const RELEASE = `${REPO}/releases/tag/v${VERSION}`;
export const MAC_INSTALL = `curl -fsSL https://fling.alen.is/install.sh | sh -s -- ${VERSION}`;
const testKey = true;

function download(system: string, suffix: string, needs: string, note: string) {
  const name = `Fling_${VERSION}${suffix}`;
  return { system, needs, name, href: `${REPO}/releases/download/v${VERSION}/${name}`, note };
}
export const DOWNLOADS = [
  download(
    "Android",
    testKey ? "_test-key.apk" : ".apk",
    "Android 13 or later",
    testKey
      ? "Signed with a test key. Uninstall your older copy of Fling first, then open the APK on your phone."
      : "Open the APK on your phone and allow installation when asked.",
  ),
  download(
    "Mac",
    "_universal.dmg",
    "macOS 11 or later, Intel or Apple silicon",
    "Drag Fling to Applications. It isn’t notarised. If macOS stops it, choose Open Anyway under Privacy & Security in System Settings.",
  ),
  download(
    "Windows",
    "_x64-setup.exe",
    "Windows 10 or 11, x64",
    "This build hasn’t been run on Windows yet. It’s unsigned, so expect a SmartScreen warning.",
  ),
];
