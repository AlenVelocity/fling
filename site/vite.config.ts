import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

// The landing page. `npm run build` leaves a static folder, site/dist, that
// any host can serve; vercel.json beside this file tells Vercel how.
export default defineConfig({
  plugins: [react()],
  clearScreen: false,
  server: {
    fs: { allow: [".", "../pc/src/landings", "../pc/src/cloth"] },
    port: 1422,
    strictPort: true,
    host: "127.0.0.1",
  },
  build: { outDir: "dist", emptyOutDir: true, target: "es2022" },
});
