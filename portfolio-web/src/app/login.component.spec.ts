import { provideRouter } from '@angular/router';
import { TestBed } from '@angular/core/testing';
import { signal } from '@angular/core';
import { of } from 'rxjs';

import { AuthService } from './auth.service';
import { LoginComponent } from './login.component';
import { AuthenticatedUser } from './portfolio-api.types';

describe('LoginComponent', () => {
  const user = signal<AuthenticatedUser | null>(null);
  beforeEach(async () => {
    user.set(null);
    await TestBed.configureTestingModule({
      imports: [LoginComponent],
      providers: [provideRouter([]), { provide: AuthService, useValue: { user, refresh: () => of(user()), logout: vi.fn() } }],
    }).compileComponents();
  });

  it('offers the standard backend authorization entry point', () => {
    const fixture = TestBed.createComponent(LoginComponent);
    fixture.detectChanges();

    const link = fixture.nativeElement.querySelector('.sign-in') as HTMLAnchorElement;
    expect(link.textContent).toContain('Sign in with Pocket ID');
    expect(link.getAttribute('href')).toBe('/oauth2/authorization/pocket-id');
    expect((fixture.nativeElement as HTMLElement).querySelector('input[type="password"]')).toBeNull();
  });

  it('shows how to regain access when Pocket ID blocks an existing session', () => {
    user.set({ id: 'user-id', email: null, displayName: 'Display', accessGranted: false, canViewStatus: false });
    const fixture = TestBed.createComponent(LoginComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('h1').textContent).toContain('Access suspended');
    expect(fixture.nativeElement.textContent).toContain('Contact your Pocket ID administrator');
    expect(fixture.nativeElement.textContent).toContain('Check access again');
  });
});
