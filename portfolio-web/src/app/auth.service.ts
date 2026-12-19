import { DOCUMENT } from '@angular/common';
import { HttpErrorResponse, HttpXsrfTokenExtractor } from '@angular/common/http';
import { inject, Injectable, signal } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, Observable, of, tap } from 'rxjs';

import { AuthenticatedUser } from './portfolio-api.types';
import { PortfolioApiService } from './portfolio-api.service';

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly api = inject(PortfolioApiService);
  private readonly router = inject(Router);
  private readonly document = inject(DOCUMENT);
  private readonly xsrf = inject(HttpXsrfTokenExtractor);

  readonly user = signal<AuthenticatedUser | null>(null);

  refresh(): Observable<AuthenticatedUser | null> {
    return this.api.getCurrentUser().pipe(
      tap((user) => this.user.set(user)),
      catchError((error: unknown) => {
        this.user.set(null);
        if (error instanceof HttpErrorResponse && error.status === 401) return of(null);
        throw error;
      }),
    );
  }

  logout(): void {
    const token = this.xsrf.getToken();
    if (!token) {
      this.user.set(null);
      void this.router.navigate(['/login']);
      return;
    }

    const form = this.document.createElement('form');
    form.action = '/api/auth/logout';
    form.method = 'post';
    form.hidden = true;
    const csrf = this.document.createElement('input');
    csrf.type = 'hidden';
    csrf.name = '_csrf';
    csrf.value = token;
    form.append(csrf);
    this.document.body.append(form);
    form.submit();
  }
}
