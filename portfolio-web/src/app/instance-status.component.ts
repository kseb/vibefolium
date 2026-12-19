import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Router, RouterLink } from '@angular/router';
import { ButtonModule } from 'primeng/button';
import { finalize } from 'rxjs';

import { I18nService } from './i18n.service';
import { numberFormatter } from './intl-formatters';
import { PortfolioApiService } from './portfolio-api.service';
import { CleanupJobStatus, InstanceStatus, QuoteIssue } from './portfolio-api.types';
import { UiDatePipe } from './ui-date.pipe';
import { UiTextPipe } from './ui-text.pipe';

const dataUnits = [
  ['gigabyte', 1_000_000_000],
  ['megabyte', 1_000_000],
  ['kilobyte', 1_000],
] as const;

@Component({
  selector: 'app-instance-status',
  imports: [ButtonModule, RouterLink, UiDatePipe, UiTextPipe],
  templateUrl: './instance-status.component.html',
  styleUrl: './instance-status.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class InstanceStatusComponent {
  private readonly api = inject(PortfolioApiService);
  private readonly router = inject(Router);
  private readonly i18n = inject(I18nService);
  private readonly destroyRef = inject(DestroyRef);

  readonly report = signal<InstanceStatus | null>(null);
  readonly loading = signal(false);
  readonly failed = signal(false);

  readonly jobNames: Record<CleanupJobStatus['job'], string> = {
    CSV_SESSIONS: 'CSV sessions',
    CSV_BATCHES: 'CSV batches',
    PDF_SESSIONS: 'PDF sessions',
    RECONCILIATION: 'Reconciliation runs',
    POCKET_ID_ACCOUNTS: 'Data of removed Pocket ID accounts',
  };
  readonly jobStates: Record<CleanupJobStatus['state'], string> = {
    WAITING: 'Waiting for first run',
    RUNNING: 'Running',
    SUCCESS: 'Succeeded',
    FAILED: 'Completed with errors',
  };
  readonly quoteKinds: Record<QuoteIssue['kind'], string> = {
    LATEST: 'Current quotes',
    HISTORICAL: 'Price history',
  };
  readonly quoteSources: Record<QuoteIssue['source'], string> = {
    SCHEDULED: 'Scheduled refresh',
    DEMAND: 'On demand',
    MANUAL: 'Manual',
  };
  readonly quoteProblems: Record<QuoteIssue['problem'], string> = {
    PROVIDER_ERROR: 'Quote provider error',
    NO_DATA: 'No usable quotes returned',
    INVALID_DATA: 'Invalid quote data',
    AUTHENTICATION: 'Quote provider sign-in required',
    RATE_LIMITED: 'Quote provider rate limit',
  };

  constructor() {
    this.refresh();
  }

  refresh(): void {
    if (this.loading()) return;
    this.loading.set(true);
    this.api.getInstanceStatus().pipe(
      takeUntilDestroyed(this.destroyRef),
      finalize(() => this.loading.set(false)),
    ).subscribe({
      next: report => {
        this.report.set(report);
        this.failed.set(false);
      },
      error: (error: unknown) => {
        if (error instanceof HttpErrorResponse && (error.status === 401 || error.status === 403)) {
          this.report.set(null);
          void this.router.navigateByUrl(error.status === 401 ? '/login' : '/', { replaceUrl: true });
        }
        this.failed.set(true);
      },
    });
  }

  number(value: number | null): string {
    return value === null ? '—' : numberFormatter(this.i18n.locale()).format(value);
  }

  bytes(value: number): string {
    const [unit, divisor] = dataUnits.find(([, divisor]) => value >= divisor) ?? ['byte', 1];
    return numberFormatter(this.i18n.locale(), {
      style: 'unit', unit, unitDisplay: 'short', maximumFractionDigits: 1,
    }).format(value / divisor);
  }

  duration(milliseconds: number | null): string {
    if (milliseconds === null) return '—';
    const seconds = milliseconds >= 1000;
    return numberFormatter(this.i18n.locale(), {
      style: 'unit', unit: seconds ? 'second' : 'millisecond', unitDisplay: 'short', maximumFractionDigits: 1,
    }).format(seconds ? milliseconds / 1000 : milliseconds);
  }
}
