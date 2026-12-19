import { provideHttpClient } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';

import { AuthService } from './auth.service';
import { WorkspaceShellComponent } from './workspace-shell.component';

describe('WorkspaceShellComponent', () => {
  it('offers system status as the last navigation entry only when permitted', () => {
    TestBed.configureTestingModule({
      imports: [WorkspaceShellComponent],
      providers: [provideHttpClient(), provideRouter([])],
    });
    const fixture = TestBed.createComponent(WorkspaceShellComponent);
    const user = { id: 'user', email: 'user@example.test', displayName: 'Test User', accessGranted: true };
    const auth = TestBed.inject(AuthService);

    auth.user.set({ ...user, canViewStatus: false });
    fixture.detectChanges();
    const navigation: HTMLElement = fixture.nativeElement.querySelector('.desktop-sidebar nav');
    expect(navigation.querySelector('a[href="/admin/status"]')).toBeNull();

    auth.user.set({ ...user, canViewStatus: true });
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.user-menu-panel a[href="/admin/status"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('.user-menu-panel app-language-control')).not.toBeNull();
    expect(navigation.lastElementChild?.getAttribute('href')).toBe('/admin/status');
    expect(navigation.lastElementChild?.textContent?.trim()).toBe('System status');
  });
});
