import { UI_PRIMITIVES } from './ui-primitives';
import { Router, RouterLink } from '@angular/router';
import { LanguageControlComponent } from './language-control.component';
import { UiTextPipe } from './ui-text.pipe';
import { ButtonModule } from 'primeng/button';
import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { AuthService } from './auth.service';

@Component({
  imports: [...UI_PRIMITIVES, RouterLink, LanguageControlComponent, UiTextPipe, ButtonModule],
  selector: 'app-login',
  templateUrl: './login.component.html',
  styleUrl: './login.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class LoginComponent {
  readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  readonly error = signal(false);

  constructor() {
    this.auth.refresh().pipe(takeUntilDestroyed()).subscribe({
      next: user => {
        if (user?.accessGranted) void this.router.navigate(['/']);
      },
      error: () => this.error.set(true),
    });
  }
}
