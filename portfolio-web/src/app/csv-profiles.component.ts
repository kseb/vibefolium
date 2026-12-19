import { UiErrorComponent } from './ui-error.component';
import { I18nService } from './i18n.service';
import { UI_PRIMITIVES } from './ui-primitives';
import { UiTextPipe } from './ui-text.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { finalize, forkJoin } from 'rxjs';

import { PortfolioApiService } from './portfolio-api.service';
import { AccountInfo, CsvImportProfile, CsvProfileColumn, PortfolioInfo } from './portfolio-api.types';

@Component({
  selector: 'app-csv-profiles',
  imports: [UiErrorComponent, ...UI_PRIMITIVES, UiTextPipe, ButtonModule, InputTextModule, FormsModule, RouterLink],
  templateUrl: './csv-profiles.component.html',
  styleUrl: './csv-profiles.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CsvProfilesComponent {
  readonly i18n = inject(I18nService);
  private readonly api = inject(PortfolioApiService);
  private readonly route = inject(ActivatedRoute);

  readonly documentId = this.route.snapshot.paramMap.get('documentId') ?? '';
  readonly profiles = signal<CsvImportProfile[]>([]);
  readonly accounts = signal<AccountInfo[]>([]);
  readonly portfolios = signal<PortfolioInfo[]>([]);
  readonly loading = signal(true);
  readonly message = signal<string | null>(null);
  readonly messageParams = signal<Record<string, string | number>>({});
  readonly error = signal<string | null>(null);
  readonly savingProfileIds = signal<ReadonlySet<string>>(new Set());
  readonly profileMessages = signal<Record<string, { kind: 'success' | 'error'; text: string; params?: Record<string, string | number> }>>({});

  constructor() {
    this.load();
  }

  change(profileId: string, field: keyof CsvImportProfile, value: unknown): void {
    this.profiles.update((profiles) => profiles.map((profile) => profile.id === profileId
      ? { ...profile, [field]: value } : profile));
    this.clearProfileMessage(profileId);
  }

  changeColumn(profileId: string, index: number, field: keyof CsvProfileColumn, value: string | null): void {
    this.profiles.update((profiles) => profiles.map((profile) => profile.id === profileId ? {
      ...profile,
      columns: profile.columns.map((column, position) => position === index
        ? { ...column, [field]: value } : column),
    } : profile));
    this.clearProfileMessage(profileId);
  }

  changeTypeMapping(profileId: string, sourceHeader: string, headerOccurrence: number,
    targetType: string, csvValue: string): void {
    this.profiles.update((profiles) => profiles.map((profile) => profile.id === profileId ? {
      ...profile,
      columns: profile.columns.map((column) => column.sourceHeader === sourceHeader
        && column.headerOccurrence === headerOccurrence ? {
        ...column,
        typeMappings: column.typeMappings.map((mapping) => mapping.targetType === targetType
          ? { ...mapping, csvValue } : mapping),
      } : column),
    } : profile));
    this.clearProfileMessage(profileId);
  }

  save(profile: CsvImportProfile): void {
    this.message.set(null);
    this.error.set(null);
    this.savingProfileIds.update((ids) => new Set(ids).add(profile.id));
    this.clearProfileMessage(profile.id);
    this.api.updateCsvProfile(this.documentId, profile.id, {
      name: profile.name, importType: profile.importType, skipRows: profile.skipRows,
      skipTrailingRows: profile.skipTrailingRows,
      delimiter: profile.delimiter, targetAccountId: profile.targetAccountId,
      targetPortfolioId: profile.targetPortfolioId, columns: profile.columns,
      fileNamePattern: profile.fileNamePattern,
    }).pipe(finalize(() => this.savingProfileIds.update((ids) => {
      const updated = new Set(ids); updated.delete(profile.id); return updated;
    }))).subscribe({
      next: (updated) => {
        this.profiles.update((profiles) => profiles.map((candidate) => candidate.id === updated.id
          ? updated : candidate));
        this.messageParams.set({ name: updated.name });
        this.message.set('Profile “{{name}}” saved.');
        this.setProfileMessage(profile.id, 'success', 'Profile “{{name}}” saved.', { name: updated.name });
      },
      error: (error) => {
        const message = this.errorMessage(error, 'The profile could not be saved.');
        this.error.set(message);
        this.setProfileMessage(profile.id, 'error', message);
      },
    });
  }

  isSaving(profileId: string): boolean {
    return this.savingProfileIds().has(profileId);
  }

  delete(profile: CsvImportProfile): void {
    if (!window.confirm(this.i18n.text('Delete profile “{{name}}”?', { name: profile.name }))) return;
    this.api.deleteCsvProfile(this.documentId, profile.id).subscribe({
      next: () => {
        this.profiles.update((profiles) => profiles.filter((candidate) => candidate.id !== profile.id));
        this.messageParams.set({ name: profile.name });
        this.message.set('Profile “{{name}}” deleted.');
      },
      error: (error) => this.fail(error, 'The profile could not be deleted.'),
    });
  }

  private load(): void {
    forkJoin({ profiles: this.api.getCsvProfiles(this.documentId),
      accounts: this.api.getAccounts(this.documentId), portfolios: this.api.getPortfolios(this.documentId) })
      .subscribe({
        next: ({ profiles, accounts, portfolios }) => {
          this.profiles.set(profiles); this.accounts.set(accounts); this.portfolios.set(portfolios);
          this.loading.set(false);
        },
        error: (error) => { this.loading.set(false); this.fail(error, 'CSV profiles could not be loaded.'); },
      });
  }

  private fail(error: unknown, fallback: string): void {
    this.error.set(this.errorMessage(error, fallback));
  }

  private errorMessage(error: unknown, fallback: string): string {
    return error instanceof HttpErrorResponse && error.error?.message ? error.error.message : fallback;
  }

  private clearProfileMessage(profileId: string): void {
    this.profileMessages.update((messages) => {
      const updated = { ...messages }; delete updated[profileId]; return updated;
    });
  }

  private setProfileMessage(profileId: string, kind: 'success' | 'error', text: string, params: Record<string, string | number> = {}): void {
    this.profileMessages.update((messages) => ({ ...messages, [profileId]: { kind, text, params } }));
  }
}
