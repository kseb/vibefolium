import { numberFormatter } from './intl-formatters';
import { UiErrorComponent } from './ui-error.component';
import { UI_PRIMITIVES } from './ui-primitives';
import { I18nService } from './i18n.service';
import { UiTextPipe } from './ui-text.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, DestroyRef, inject, input, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { PortfolioApiService } from './portfolio-api.service';
import { TransactionSharesPreview } from './portfolio-api.types';

@Component({
  selector: 'app-transaction-shares-correct',
  imports: [UiErrorComponent, ...UI_PRIMITIVES, UiTextPipe, ButtonModule, InputTextModule, FormsModule],
  templateUrl: './transaction-shares-correct.component.html',
  styleUrl: './transaction-shares-correct.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TransactionSharesCorrectComponent {
  readonly i18n = inject(I18nService);
  readonly workspaceId = input.required<string>();
  readonly transactionId = input.required<string>();
  readonly currentShares = input.required<number | null>();
  readonly cancelled = output<void>();
  readonly completed = output<void>();
  private readonly api = inject(PortfolioApiService);
  private readonly destroyRef = inject(DestroyRef);

  readonly busy = signal(false);
  readonly error = signal('');
  readonly preview = signal<TransactionSharesPreview | null>(null);
  correctedShares: number | null = null;
  reason = '';

  formatShares(value: number | null): string {
    return value === null ? '—' : numberFormatter(this.i18n.locale(), { maximumFractionDigits: 8 }).format(value);
  }

  review(): void {
    if (this.busy()) return;
    const shares = this.correctedShares;
    if (shares === null || !Number.isFinite(shares) || shares < 0) {
      this.error.set('Enter a non-negative quantity with at most 8 decimal places.');
      return;
    }
    this.error.set('');
    this.busy.set(true);
    this.api.previewTransactionShares(this.workspaceId(), this.transactionId(), shares)
      .pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
        next: result => { this.preview.set(result); this.busy.set(false); },
        error: error => { this.error.set(this.message(error)); this.busy.set(false); },
      });
  }

  back(): void {
    if (!this.busy()) { this.preview.set(null); this.error.set(''); }
  }

  confirm(): void {
    const preview = this.preview();
    if (!preview || this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    this.api.correctTransactionShares(this.workspaceId(), this.transactionId(), preview.dataVersion,
      { shares: Number(this.correctedShares), reason: this.reason.trim() || null })
      .pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
        next: () => { this.busy.set(false); this.completed.emit(); },
        error: error => {
          this.busy.set(false);
          this.error.set(this.message(error));
          // A lost response must be resolved by a fresh preview, never by blindly repeating the write.
          this.preview.set(null);
        },
      });
  }

  private message(error: unknown): string {
    if (error instanceof HttpErrorResponse && error.error?.code === 'WORKSPACE_REVISION_CONFLICT')
      return 'The workspace changed. Review the correction again before confirming.';
    if (error instanceof HttpErrorResponse && error.status === 0)
      return 'Connection lost. Reload the security to check whether the correction completed before trying again.';
    return error instanceof HttpErrorResponse && typeof error.error?.message === 'string'
      ? error.error.message : 'Could not prepare or complete the correction. Please try again.';
  }
}
