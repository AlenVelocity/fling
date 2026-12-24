import { defineConfig } from "vite";

// Fling has four pages, each loaded by a different kind of window:
//   index.html    the tray window (pairing code, linked phones)
//   overlay.html  the see-through window a throw flies across
//   preview.html  the borderless window a thrown picture opens in
//   permit.html   what a Mac has to allow, next to System Settings
export default defineConfig({
  // Keep Rust compiler errors on screen during `tauri dev`.
  clearScreen: false,
  server: {
    // Tauri is configured to load this exact port.
    port: 1420,
    strictPort: true,
    watch: {
      ignored: ["**/src-tauri/**"],
    },
  },
  build: {
    target: "esnext",
    rolldownOptions: {
      input: {
        main: "index.html",
        overlay: "overlay.html",
        preview: "preview.html",
        permit: "permit.html",
      },
    },
  },
});
