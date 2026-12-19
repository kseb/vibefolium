import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';
import { HttpErrorResponse } from '@angular/common/http';

import { CsvProfilesComponent } from './csv-profiles.component';
import { PortfolioApiService } from './portfolio-api.service';
import { CsvImportProfile } from './portfolio-api.types';

describe('CsvProfilesComponent', () => {
  it('edits, repairs, explicitly saves, and deletes profiles', async () => {
    const profile = fixtureProfile({ targetAccountId: 'account-current', targetAccountName: 'Current account',
      targetAccountCurrency: 'EUR', status: 'ACTIVE' });
    const api = {
      getCsvProfiles: vi.fn(() => of([profile])), getAccounts: vi.fn(() => of([
        { id: 'account-current', name: 'Current account', currency: 'EUR', currentBalance: 0 },
        { id: 'account-1', name: 'Replacement account', currency: 'EUR', currentBalance: 0 },
      ])), getPortfolios: vi.fn(() => of([])),
      updateCsvProfile: vi.fn((_document, _id, request) => of({ ...profile, ...request, status: 'ACTIVE' })),
      deleteCsvProfile: vi.fn(() => of(undefined)),
    };
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    const fixture = await create(api);
    const component = fixture.componentInstance;
    const accountSelect = [...fixture.nativeElement.querySelectorAll('label')]
      .find((label: HTMLLabelElement) => label.textContent?.includes('Target account'))
      ?.querySelector('select') as HTMLSelectElement;
    expect(accountSelect.value).toBe('account-current');

    component.change(profile.id, 'name', 'Renamed');
    accountSelect.value = 'account-1';
    accountSelect.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(component.profiles()[0].targetAccountId).toBe('account-1');
    component.changeColumn(profile.id, 0, 'targetField', 'date');
    component.change(profile.id, 'fileNamePattern', 'DKB-*.csv');
    component.save(component.profiles()[0]);
    fixture.detectChanges();
    expect(api.updateCsvProfile).toHaveBeenCalledWith('document-1', 'profile-1',
      expect.objectContaining({ name: 'Renamed', targetAccountId: 'account-1', fileNamePattern: 'DKB-*.csv' }));
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Profile “Renamed” saved.');
    component.delete(component.profiles()[0]);
    expect(api.deleteCsvProfile).toHaveBeenCalledWith('document-1', 'profile-1');
  });

  it('keeps the edited target and shows an inline error when saving fails', async () => {
    const profile = fixtureProfile();
    const api = {
      getCsvProfiles: vi.fn(() => of([profile])), getAccounts: vi.fn(() => of([
        { id: 'account-1', name: 'Cash', currency: 'EUR', currentBalance: 0 },
      ])), getPortfolios: vi.fn(() => of([])),
      updateCsvProfile: vi.fn(() => throwError(() => new HttpErrorResponse({ status: 409,
        error: { message: 'Profile could not be persisted' } }))),
      deleteCsvProfile: vi.fn(() => of(undefined)),
    };
    const fixture = await create(api);
    fixture.componentInstance.change(profile.id, 'targetAccountId', 'account-1');
    fixture.componentInstance.save(fixture.componentInstance.profiles()[0]);
    fixture.detectChanges();

    expect(fixture.componentInstance.profiles()[0].targetAccountId).toBe('account-1');
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Profile could not be persisted');
    expect(fixture.componentInstance.isSaving(profile.id)).toBe(false);
  });
});

async function create(api: object) {
  await TestBed.configureTestingModule({ imports: [CsvProfilesComponent], providers: [provideRouter([]),
    { provide: PortfolioApiService, useValue: api },
    { provide: ActivatedRoute, useValue: { snapshot: { paramMap: { get: () => 'document-1' } } } }],
  }).compileComponents();
  const fixture = TestBed.createComponent(CsvProfilesComponent);
  fixture.detectChanges();
  return fixture;
}

function fixtureProfile(overrides: Partial<CsvImportProfile> = {}): CsvImportProfile {
  return { id: 'profile-1', documentId: 'document-1', name: 'Old', importType: 'account-transaction',
    skipRows: 3, skipTrailingRows: 0, delimiter: ';', targetAccountId: 'missing', targetAccountName: null,
    targetAccountCurrency: null, targetPortfolioId: null, targetPortfolioName: null,
    columns: [{ sourceHeader: 'Date', headerOccurrence: 0, targetField: 'date',
      decimalSeparator: null, typeMappings: [] }], status: 'MISSING_ACCOUNT',
    expectedHeaders: ['Date'], expectedColumnCount: 1, fileNamePattern: null,
    createdAt: '2026-08-12T10:00:00Z', updatedAt: '2026-08-12T10:00:00Z', ...overrides };
}
