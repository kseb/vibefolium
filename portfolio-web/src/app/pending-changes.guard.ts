import { CanDeactivateFn } from '@angular/router';

export const pendingChangesGuard: CanDeactivateFn<{ canLeave: () => boolean }> = component => component.canLeave();
