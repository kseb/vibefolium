import { UiErrorComponent } from './ui-error.component';
import { UI_PRIMITIVES } from './ui-primitives';
import { LanguageControlComponent } from './language-control.component';
import { I18nService } from './i18n.service';
import { UiDatePipe } from './ui-date.pipe';
import { UiTextPipe } from './ui-text.pipe';
import { ButtonModule } from 'primeng/button';
import { DialogModule } from 'primeng/dialog';
import { InputTextModule } from 'primeng/inputtext';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Router, RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';

import { DatabaseImportResult, WorkspaceInfo } from './portfolio-api.types';
import { PortfolioApiService } from './portfolio-api.service';
import { AuthService } from './auth.service';

type State = 'loading' | 'loaded' | 'error';
type ActionState = 'idle' | 'working' | 'success' | 'error';
type PortfolioAction = 'create' | 'import';

@Component({
  imports: [RouterLink, UiErrorComponent, ...UI_PRIMITIVES, LanguageControlComponent, UiDatePipe, UiTextPipe, ButtonModule, DialogModule, InputTextModule],
  selector: 'app-document-selection',
  templateUrl: './document-selection.component.html',
  styleUrl: './document-selection.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class DocumentSelectionComponent {
  private readonly api = inject(PortfolioApiService);
  private readonly router = inject(Router);
  private readonly i18n = inject(I18nService);
  private readonly destroyRef = inject(DestroyRef);
  private listRequest?: Subscription;
  readonly auth = inject(AuthService);
  readonly state = signal<State>('loading');
  readonly workspaces = signal<WorkspaceInfo[]>([]);
  readonly search = signal('');
  readonly visibleWorkspaces = computed(() => {
    const locale = this.i18n.locale();
    const query = this.search().trim().toLocaleLowerCase(locale);
    return this.workspaces().filter(workspace => workspace.name.toLocaleLowerCase(locale).includes(query));
  });
  readonly action = signal<PortfolioAction | null>(null);
  readonly dialogSize = { width: '30rem', maxWidth: 'calc(100vw - 24px)' };
  readonly errorMessage = signal('');
  readonly createState = signal<ActionState>('idle');
  readonly createError = signal('');
  readonly importState = signal<ActionState>('idle');
  readonly importError = signal('');
  readonly importResult = signal<DatabaseImportResult | null>(null);
  readonly selectedFile = signal<File | null>(null);
  readonly deletingId = signal<string | null>(null);
  readonly deleteError = signal('');

  constructor() { this.load(); }

  showAction(action: PortfolioAction): void {
    this.createState.set('idle');
    this.createError.set('');
    this.selectFile(null);
    this.action.set(action);
  }

  closeAction(): void {
    if (this.createState() === 'working' || this.importState() === 'working') return;
    this.action.set(null);
  }

  load(): void {
    this.listRequest?.unsubscribe();
    this.state.set('loading');
    this.listRequest = this.api.getWorkspaces().pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: workspaces => { this.workspaces.set(workspaces); this.state.set('loaded'); },
      error: (error: unknown) => {
        this.errorMessage.set(error instanceof HttpErrorResponse && error.status === 0
          ? 'The portfolio backend could not be reached.' : 'Your portfolios could not be loaded.');
        this.state.set('error');
      },
    });
  }

  create(nameInput: HTMLInputElement, currencyInput: HTMLInputElement): void {
    if (this.createState() === 'working') return;
    const name = nameInput.value.trim();
    if (!name) {
      this.createError.set('Enter a portfolio name.');
      nameInput.focus();
      return;
    }
    this.createState.set('working'); this.createError.set('');
    this.api.createWorkspace(name, currencyInput.value.trim().toUpperCase()).subscribe({
      next: workspace => { this.createState.set('success'); void this.open(workspace); },
      error: error => { this.createError.set(this.message(error, 'The portfolio could not be created.')); this.createState.set('error'); },
    });
  }

  selectFile(event: Event | null): void {
    const input = event?.target as HTMLInputElement | undefined;
    this.selectedFile.set(input?.files?.item(0) ?? null);
    this.importResult.set(null); this.importError.set(''); this.importState.set('idle');
  }

  importPortfolio(nameInput: HTMLInputElement, passwordInput: HTMLInputElement): void {
    const file = this.selectedFile();
    if (!file || this.importState() === 'working') return;
    this.importState.set('working'); this.importError.set('');
    this.api.importPortfolio(file, nameInput.value, passwordInput.value).subscribe({
      next: result => { passwordInput.value = ''; this.importResult.set(result); this.importState.set('success'); this.load(); },
      error: error => { passwordInput.value = ''; this.importError.set(this.message(error, 'The Portfolio Performance import failed.')); this.importState.set('error'); },
    });
  }

  open(workspace: WorkspaceInfo): Promise<boolean> {
    return this.router.navigate(['/workspaces', workspace.id, 'overview']);
  }

  deleteWorkspace(workspace: WorkspaceInfo): void {
    if (this.deletingId()) return;
    const prompt = this.i18n.text('Permanently delete “{{name}}” and all its data?', { name: workspace.name });
    if (!globalThis.confirm(prompt)) return;

    this.deletingId.set(workspace.id);
    this.deleteError.set('');
    this.api.deleteWorkspace(workspace.id).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: () => {
        if (this.importResult()?.workspace.id === workspace.id) {
          this.importResult.set(null);
          this.importState.set('idle');
        }
        this.deletingId.set(null);
        this.load();
      },
      error: error => {
        this.deletingId.set(null);
        this.deleteError.set(this.message(error, 'The portfolio could not be deleted.'));
      },
    });
  }

  logout(): void { this.auth.logout(); }

  private message(error: unknown, fallback: string): string {
    if (error instanceof HttpErrorResponse && typeof error.error?.message === 'string') return error.error.message;
    return error instanceof HttpErrorResponse && error.status === 0 ? 'The portfolio backend could not be reached.' : fallback;
  }
}
