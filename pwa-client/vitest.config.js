import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  test: {
    environment: 'jsdom',
    env: {
      VITE_DATA_MODE: 'mock',
    },
    include: ['src/**/*.component.test.jsx'],
    restoreMocks: true,
  },
});
