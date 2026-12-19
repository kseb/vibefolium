import { defineConfig } from 'vitest/config';

// Bound worker count keeps first-time PrimeNG compilation reliable on local machines.
export default defineConfig({ test: { maxWorkers: 2 } });
