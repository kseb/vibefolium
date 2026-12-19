import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { map } from 'rxjs';

import { AuthService } from './auth.service';

export const authGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  const router = inject(Router);
  return auth.refresh().pipe(map((user) => user?.accessGranted || router.createUrlTree(['/login'])));
};

export const statusAdminGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  const router = inject(Router);
  return auth.refresh().pipe(map((user) => {
    if (!user?.accessGranted) return router.createUrlTree(['/login']);
    return user.canViewStatus || router.createUrlTree(['/']);
  }));
};
