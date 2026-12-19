import { UiErrorComponent } from './ui-error.component';
import { UI_PRIMITIVES } from './ui-primitives';
import { UiTextPipe } from './ui-text.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, DestroyRef, inject, input, OnInit, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { PortfolioApiService } from './portfolio-api.service';
import { MergeSecurityOption, SecurityMergePreview, SecurityMergeRequest } from './portfolio-api.types';

@Component({
  selector: 'app-security-merge',
  imports: [UiErrorComponent, ...UI_PRIMITIVES, UiTextPipe, ButtonModule, InputTextModule, FormsModule],
  templateUrl: './security-merge.component.html',
  styleUrl: './security-merge.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SecurityMergeComponent implements OnInit {
  readonly workspaceId = input.required<string>();
  readonly securityId = input.required<string>();
  readonly initialOtherId = input('');
  readonly cancelled = output<void>();
  readonly completed = output<void>();
  private readonly api = inject(PortfolioApiService);
  private readonly destroyRef = inject(DestroyRef);
  readonly options = signal<MergeSecurityOption[]>([]);
  readonly loading = signal(true);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly preview = signal<SecurityMergePreview | null>(null);
  request: SecurityMergeRequest = { otherSecurityId: '', ratio: 1, pricePreference: 'OTHER', classificationPreference: 'CURRENT' };

  ngOnInit(): void {
    this.request.otherSecurityId = this.initialOtherId();
    this.api.getSecurityMergeOptions(this.workspaceId(), this.securityId()).pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: options => { this.options.set(options); this.loading.set(false); },
        error: error => { this.loading.set(false); this.error.set(this.message(error)); },
      });
  }

  review(): void {
    if (this.busy()) return;
    this.error.set('');
    this.busy.set(true);
    this.api.previewSecurityMerge(this.workspaceId(), this.securityId(), this.request)
      .pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
        next: preview => { this.preview.set(preview); this.busy.set(false); },
        error: error => { this.error.set(this.message(error)); this.busy.set(false); },
      });
  }

  back(): void { if (!this.busy()) { this.preview.set(null); this.error.set(''); } }

  confirm(): void {
    const preview = this.preview();
    if (!preview || this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    this.api.mergeSecurities(this.workspaceId(), this.securityId(), preview.dataVersion, preview.request)
      .pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
        next: () => { this.busy.set(false); this.completed.emit(); },
        error: error => {
          this.busy.set(false);
          this.error.set(this.message(error));
          // A lost response must be resolved by a fresh preview, never by blindly repeating a destructive request.
          this.preview.set(null);
        },
      });
  }

  private message(error: unknown): string {
    if (error instanceof HttpErrorResponse && error.error?.code === 'WORKSPACE_REVISION_CONFLICT')
      return 'The workspace changed. Review the merge again before confirming.';
    if (error instanceof HttpErrorResponse && error.status === 0)
      return 'Connection lost. Reload the security to check whether the merge completed before trying again.';
    return error instanceof HttpErrorResponse && typeof error.error?.message === 'string'
      ? error.error.message : 'Could not prepare or complete the merge. Please try again.';
  }
}
