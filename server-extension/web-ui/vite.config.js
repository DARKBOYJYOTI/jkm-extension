import { defineConfig } from 'vite';
import { svelte } from '@sveltejs/vite-plugin-svelte';

export default defineConfig({
  plugins: [svelte()],
  build: {
    outDir: '../src/main/assets/web',
    emptyOutDir: true,
    assetsInlineLimit: 4096
  }
});
