import { defineConfig } from 'vite';

// Desktop's shared TSX uses the automatic JSX runtime.
export default defineConfig({ esbuild: { jsx: 'automatic' } });
